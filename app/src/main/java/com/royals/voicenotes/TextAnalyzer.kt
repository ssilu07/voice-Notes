package com.royals.voicenotes

object TextAnalyzer {

    private val STOP_WORDS = setOf(
        "a", "an", "the", "is", "it", "in", "on", "at", "to", "for", "of", "and", "or",
        "but", "not", "with", "as", "by", "from", "that", "this", "was", "are", "be",
        "been", "being", "have", "has", "had", "do", "does", "did", "will", "would",
        "could", "should", "may", "might", "shall", "can", "need", "dare", "ought",
        "used", "i", "me", "my", "we", "our", "you", "your", "he", "him", "his",
        "she", "her", "they", "them", "their", "what", "which", "who", "whom",
        "so", "than", "too", "very", "just", "because", "if", "when", "where",
        "how", "all", "each", "every", "both", "few", "more", "most", "other",
        "some", "such", "no", "nor", "only", "own", "same", "also", "into",
        "about", "up", "out", "off", "over", "under", "again", "then", "once",
        "here", "there", "why", "am", "were", "its", "let", "us",
        // Hindi common stop words
        "ka", "ki", "ke", "ko", "hai", "hain", "tha", "thi", "the", "ye", "wo",
        "se", "me", "mein", "par", "pe", "aur", "ya", "nahi", "nhi", "bhi",
        "kya", "kab", "kaise", "kahan", "kaun", "jo", "jab", "jaise"
    )

    /**
     * Extractive summarization: scores sentences by word frequency and returns top N.
     */
    fun summarize(text: String, maxSentences: Int = Constants.DEFAULT_SUMMARY_SENTENCES): String {
        if (text.isBlank()) return "Nothing to summarize."

        val sentences = splitSentences(text)
        if (sentences.size <= maxSentences) return text.trim()

        // Build word frequency map (excluding stop words)
        val wordFreq = mutableMapOf<String, Int>()
        sentences.forEach { sentence ->
            extractWords(sentence).forEach { word ->
                if (word !in STOP_WORDS && word.length >= Constants.MIN_WORD_LENGTH) {
                    wordFreq[word] = (wordFreq[word] ?: 0) + 1
                }
            }
        }

        if (wordFreq.isEmpty()) return sentences.take(maxSentences).joinToString(". ") + "."

        val maxFreq = wordFreq.values.max()

        // Score each sentence
        val scored = sentences.mapIndexed { index, sentence ->
            val words = extractWords(sentence)
            val score = if (words.isEmpty()) 0.0 else {
                words.sumOf { word ->
                    (wordFreq[word] ?: 0).toDouble() / maxFreq
                } / words.size +
                    // Slight bonus for earlier sentences (positional bias)
                    (if (index == 0) 0.2 else 0.0)
            }
            IndexedValue(index, sentence) to score
        }

        // Pick top N sentences, return in original order
        return scored
            .sortedByDescending { it.second }
            .take(maxSentences)
            .sortedBy { it.first.index }
            .joinToString(". ") { it.first.value.trim() }
            .let { if (it.endsWith(".")) it else "$it." }
    }

    /**
     * Extract keywords/tags from text by word frequency (excluding stop words).
     */
    fun generateTags(text: String, maxTags: Int = Constants.DEFAULT_MAX_TAGS): List<String> {
        if (text.isBlank()) return emptyList()

        val wordFreq = mutableMapOf<String, Int>()
        extractWords(text).forEach { word ->
            if (word !in STOP_WORDS && word.length >= Constants.MIN_WORD_LENGTH) {
                wordFreq[word] = (wordFreq[word] ?: 0) + 1
            }
        }

        return wordFreq.entries
            .sortedByDescending { it.value }
            .take(maxTags)
            .map { "#${it.key}" }
    }

    /**
     * Extracts actionable tasks / to-dos from note text.
     * Supports both English and Hindi task patterns.
     */
    fun extractActionItems(text: String): List<String> {
        if (text.isBlank()) return emptyList()

        val candidates = mutableListOf<String>()
        val lines = text.split("\n").flatMap { splitSentences(it) }

        val actionRegexes = listOf(
            Regex("(?i)\\b(?:need to|must|have to|should|remember to|don't forget to|todo:?|action item:?)\\s+([^.!?\\n]+)"),
            Regex("(?i)\\b(?:call|email|text|contact|send|buy|order|purchase|schedule|arrange|finish|complete|submit|clean|check)\\s+([a-zA-Z0-9\\s]{3,40})"),
            Regex("(?i)([^.!?\\n]+?\\s+(?:karna hai|karni hai|karne hai|bhejna hai|kharidna hai|batana hai|call karna))")
        )

        for (line in lines) {
            val trimmed = line.trim().replace(Regex("^[•\\-*\\d.]+\\s*"), "")
            if (trimmed.length < 5) continue

            var matched = false
            for (regex in actionRegexes) {
                val match = regex.find(trimmed)
                if (match != null) {
                    val rawItem = if (match.groupValues.size > 1 && match.groupValues[1].isNotBlank()) {
                        match.groupValues[1].trim()
                    } else {
                        trimmed
                    }

                    val cleaned = rawItem
                        .replace(Regex("^to\\s+", RegexOption.IGNORE_CASE), "")
                        .trim()

                    if (cleaned.length >= 4) {
                        candidates.add(cleaned.replaceFirstChar { it.uppercase() })
                        matched = true
                        break
                    }
                }
            }

            // Also capture explicit bullet points that look like tasks
            if (!matched && (line.trim().startsWith("- [ ]") || line.trim().startsWith("todo:"))) {
                val clean = trimmed.replace(Regex("^(?:- \\[ \\]|todo:)\\s*", RegexOption.IGNORE_CASE), "").trim()
                if (clean.length >= 4) {
                    candidates.add(clean.replaceFirstChar { it.uppercase() })
                }
            }
        }

        return candidates.distinct().take(10)
    }

    /**
     * Generates a concise, meaningful title from text rather than an arbitrary character cut.
     */
    fun generateSmartTitle(text: String, maxLength: Int = Constants.MAX_TITLE_LENGTH): String {
        val clean = text.trim()
            .replace(Regex("^(?:this is a note about|note about|remind me to|today's note|note:|memo:)\\s*", RegexOption.IGNORE_CASE), "")
            .trim()

        if (clean.isBlank()) return "Voice Note"

        val firstSentence = splitSentences(clean).firstOrNull() ?: clean
        if (firstSentence.length <= maxLength) {
            return firstSentence.replaceFirstChar { it.uppercase() }
        }

        // Cut cleanly at word boundary
        val words = firstSentence.split("\\s+".toRegex())
        val sb = StringBuilder()
        for (w in words) {
            if (sb.length + w.length + 1 <= maxLength) {
                if (sb.isNotEmpty()) sb.append(" ")
                sb.append(w)
            } else {
                break
            }
        }

        val result = sb.toString().trim()
        return if (result.isNotEmpty()) "$result..." else firstSentence.take(maxLength) + "..."
    }

    /**
     * Generates an attractive structured summary including Key Highlights and Action Items.
     */
    fun generateStructuredSummary(text: String): String {
        if (text.isBlank()) return "Nothing to summarize."

        val summary = summarize(text, maxSentences = 3)
        val actionItems = extractActionItems(text)
        val tags = generateTags(text, maxTags = 4)

        val sb = StringBuilder()
        sb.append("📋 Summary:\n").append(summary).append("\n\n")

        if (actionItems.isNotEmpty()) {
            sb.append("⚡ Action Items:\n")
            actionItems.forEach { item ->
                sb.append("• ").append(item).append("\n")
            }
            sb.append("\n")
        }

        if (tags.isNotEmpty()) {
            sb.append("🏷️ Tags: ").append(tags.joinToString("  "))
        }

        return sb.toString().trim()
    }

    private fun splitSentences(text: String): List<String> {
        return text.split(Regex("[.!?]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    private fun extractWords(text: String): List<String> {
        return text.lowercase()
            .replace(Regex("[^a-zA-Z0-9\\s]"), "")
            .split("\\s+".toRegex())
            .filter { it.isNotBlank() }
    }
}
