package com.royals.voicenotes

import android.content.Context
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.flow.Flow

class NoteRepository(
    private val noteDao: NoteDao,
    private val appContext: Context? = null
) {
    val allNotes: LiveData<List<Note>> = noteDao.getAllNotes()
    val allNotesFlow: Flow<List<Note>> = noteDao.getAllNotesFlow()

    fun searchNotes(query: String): LiveData<List<Note>> {
        val trimmed = query.trim()
        // Use LIKE fallback for very short queries; FTS needs meaningful tokens
        if (trimmed.length < 2) {
            return noteDao.searchNotesLike(trimmed)
        }
        val ftsQuery = buildFtsQuery(trimmed) ?: return noteDao.searchNotesLike(trimmed)
        return try {
            val sqlQuery = SimpleSQLiteQuery(
                "SELECT notes.* FROM notes JOIN notes_fts ON notes.id = notes_fts.docid WHERE notes.isArchived = 0 AND notes_fts MATCH ? ORDER BY notes.isPinned DESC, notes.id DESC",
                arrayOf(ftsQuery)
            )
            noteDao.searchNotesFts(sqlQuery)
        } catch (e: Exception) {
            Log.w("NoteRepository", "FTS search failed, falling back to LIKE", e)
            noteDao.searchNotesLike(trimmed)
        }
    }

    private fun refreshWidgets() {
        appContext?.let { NoteWidgetProvider.refreshWidgets(it) }
    }

    fun getNotesByCategory(category: String): LiveData<List<Note>> = noteDao.getNotesByCategory(category)

    fun getArchivedNotes(): LiveData<List<Note>> = noteDao.getArchivedNotes()

    fun getNotesWithActiveReminders(): LiveData<List<Note>> =
        noteDao.getNotesWithActiveReminders(System.currentTimeMillis())

    suspend fun insert(note: Note): Long = noteDao.insert(note).also { refreshWidgets() }

    suspend fun update(note: Note): Int = noteDao.update(note).also { refreshWidgets() }

    suspend fun delete(note: Note): Int = noteDao.delete(note).also { refreshWidgets() }

    suspend fun deleteAll(): Int = noteDao.deleteAll().also { refreshWidgets() }

    suspend fun getNotesCount(): Int = noteDao.getNotesCount()

    suspend fun getTotalWordCount(): Int = noteDao.getTotalWordCount() ?: 0

    suspend fun getAllNotesList(): List<Note> = noteDao.getAllNotesList()

    suspend fun getAllNotesIncludingArchived(): List<Note> = noteDao.getAllNotesIncludingArchived()

    suspend fun getNoteById(noteId: Int): Note? = noteDao.getNoteById(noteId)

    suspend fun updatePinStatus(noteId: Int, isPinned: Boolean) {
        noteDao.updatePinStatus(noteId, isPinned)
        refreshWidgets()
    }

    suspend fun updateArchiveStatus(noteId: Int, isArchived: Boolean) {
        noteDao.updateArchiveStatus(noteId, isArchived)
        refreshWidgets()
    }

    suspend fun updateReminderTime(noteId: Int, reminderTime: Long?) = noteDao.updateReminderTime(noteId, reminderTime)

    companion object {
        private val NON_WORD_REGEX = Regex("[^\\p{L}\\p{N}]+")

        /**
         * Sanitize user input into a safe FTS4 MATCH expression with prefix matching.
         * Strips non-alphanumeric characters and lowercases tokens so FTS4 operators
         * (AND, OR, NOT, NEAR) and punctuation (-, :, *, ", (, ), /, +) cannot cause
         * SQLiteException. Returns null if no valid alphanumeric tokens remain.
         */
        fun buildFtsQuery(query: String): String? {
            val tokens = query.trim()
                .split(NON_WORD_REGEX)
                .map { it.lowercase() }
                .filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return null
            return tokens.joinToString(" ") { "$it*" }
        }
    }
}
