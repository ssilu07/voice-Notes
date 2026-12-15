package com.royals.voicenotes

object VoiceCommandProcessor {

    sealed class Command {
        object GoHome : Command()
        object GoNotes : Command()
        object GoTasks : Command()
        object NewVoiceNote : Command()
        object NewAudioNote : Command()
        object GoBack : Command()
        data class AddTask(val text: String) : Command()
        data class Unknown(val heard: String) : Command()
    }

    fun parse(input: String): Command {
        val text = input.trim().lowercase()
        return when {
            text in listOf("home", "go home", "main") -> Command.GoHome
            text in listOf("notes", "saved notes", "my notes", "open notes", "show notes") -> Command.GoNotes
            text in listOf("tasks", "my tasks", "open tasks", "show tasks", "todo", "to do") -> Command.GoTasks
            text in listOf("new note", "create note", "add note", "take note", "dictate") -> Command.NewVoiceNote
            text in listOf("audio note", "record audio", "new recording", "record") -> Command.NewAudioNote
            text in listOf("back", "go back", "return", "previous") -> Command.GoBack
            text.startsWith("add task") || text.startsWith("new task") || text.startsWith("create task") || text.startsWith("task add") -> {
                val taskText = extractAfterKeywords(text, listOf("add task", "new task", "create task", "task add"))
                if (taskText.isNotBlank()) {
                    Command.AddTask(taskText)
                } else {
                    Command.GoTasks
                }
            }
            else -> Command.Unknown(input)
        }
    }

    private fun extractAfterKeywords(text: String, keywords: List<String>): String {
        for (kw in keywords.sortedByDescending { it.length }) {
            if (text.startsWith(kw)) {
                return text.removePrefix(kw).trim()
            }
        }
        return ""
    }

    fun getCommandsHint(): String {
        return "Try saying:\n• \"Open tasks\" / \"Open notes\" / \"Home\"\n• \"Add task buy groceries\"\n• \"New note\" / \"Audio note\"\n• \"Go back\""
    }
}
