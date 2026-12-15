package com.royals.voicenotes

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class BackupHelperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseBackupJson_v1LegacySchema_parsesNotesWithDefaults() {
        val legacyV1Json = """
            {
              "version": 1,
              "exportDate": "2026-01-10 12:00:00",
              "notesCount": 2,
              "notes": [
                {
                  "title": "Meeting Notes",
                  "content": "Discuss Q1 roadmap",
                  "timestamp": "Jan 10, 2026 - 12:00",
                  "noteType": "text",
                  "audioFilePath": "",
                  "isPinned": true,
                  "category": "work"
                },
                {
                  "title": "Quick Thought",
                  "content": "Buy milk",
                  "timestamp": "Jan 10, 2026 - 12:05"
                }
              ]
            }
        """.trimIndent()

        val result = BackupHelper.parseBackupJson(legacyV1Json)
        assertNotNull(result)
        result!!

        assertEquals(1, result.version)
        assertEquals(2, result.notes.size)
        assertTrue(result.tasks.isEmpty())

        val first = result.notes[0]
        assertEquals("Meeting Notes", first.title)
        assertEquals("Discuss Q1 roadmap", first.content)
        assertEquals(Note.TYPE_TEXT, first.noteType)
        assertNull(first.audioFilePath)
        assertTrue(first.isPinned)
        assertEquals(Note.CATEGORY_WORK, first.category)
        assertFalse(first.isArchived)
        assertNull(first.reminderTime)

        val second = result.notes[1]
        assertEquals(Note.CATEGORY_GENERAL, second.category)
        assertFalse(second.isPinned)
        assertFalse(second.isArchived)
    }

    @Test
    fun serializeAndParse_v2Schema_preservesNotesArchivedRemindersAndTasks() {
        val futureReminder = 1893456000000L
        val notes = listOf(
            Note(
                id = 10,
                title = "Active Work Note",
                content = "Finish release notes",
                timestamp = "Dec 15, 2026 - 09:00",
                noteType = Note.TYPE_TEXT,
                isPinned = true,
                category = Note.CATEGORY_WORK,
                isArchived = false,
                reminderTime = futureReminder
            ),
            Note(
                id = 11,
                title = "Archived Idea",
                content = "Old brainstorm",
                timestamp = "Dec 10, 2026 - 18:30",
                noteType = Note.TYPE_TEXT,
                isPinned = false,
                category = Note.CATEGORY_IDEAS,
                isArchived = true,
                reminderTime = null
            )
        )
        val tasks = listOf(
            Task(id = 1, title = "Send report", isCompleted = false, createdAt = 1700000000000L),
            Task(id = 2, title = "Book flight", isCompleted = true, createdAt = 1700000005000L)
        )

        val json = BackupHelper.serializeBackupJson(notes, tasks)
        val parsed = BackupHelper.parseBackupJson(json)

        assertNotNull(parsed)
        parsed!!

        assertEquals(BackupHelper.BACKUP_VERSION, parsed.version)
        assertEquals(2, parsed.notes.size)
        assertEquals(2, parsed.tasks.size)

        val activeNote = parsed.notes[0]
        assertEquals(0, activeNote.id) // ID reset for fresh Room auto-gen
        assertEquals("Active Work Note", activeNote.title)
        assertEquals(Note.CATEGORY_WORK, activeNote.category)
        assertTrue(activeNote.isPinned)
        assertFalse(activeNote.isArchived)
        assertEquals(futureReminder, activeNote.reminderTime)

        val archivedNote = parsed.notes[1]
        assertEquals("Archived Idea", archivedNote.title)
        assertEquals(Note.CATEGORY_IDEAS, archivedNote.category)
        assertTrue(archivedNote.isArchived)
        assertNull(archivedNote.reminderTime)

        assertEquals("Send report", parsed.tasks[0].title)
        assertFalse(parsed.tasks[0].isCompleted)
        assertEquals(1700000000000L, parsed.tasks[0].createdAt)

        assertEquals("Book flight", parsed.tasks[1].title)
        assertTrue(parsed.tasks[1].isCompleted)
        assertEquals(1700000005000L, parsed.tasks[1].createdAt)
    }

    @Test
    fun zipRoundTrip_includesAndExtractsAudioFilesAndRemapsPath() {
        val sourceAudio = tempFolder.newFile("voice_recording_20261215.m4a")
        val fakeAudioBytes = byteArrayOf(0x00, 0x01, 0x02, 0x7F, 0x42)
        sourceAudio.writeBytes(fakeAudioBytes)

        val notes = listOf(
            Note(
                id = 5,
                title = "Voice Recording 10:15",
                content = "Audio note",
                timestamp = "Dec 15, 2026 - 10:15",
                noteType = Note.TYPE_AUDIO,
                audioFilePath = sourceAudio.absolutePath,
                category = Note.CATEGORY_PERSONAL
            )
        )
        val tasks = listOf(Task(title = "Review recording"))

        val zipBytesOut = ByteArrayOutputStream()
        BackupHelper.writeBackupZip(zipBytesOut, notes, tasks)

        val restoreDir = tempFolder.newFolder("RestoredAudio")
        val restored = BackupHelper.restoreBackupFromStream(
            ByteArrayInputStream(zipBytesOut.toByteArray()),
            restoreDir
        )

        assertNotNull(restored)
        restored!!

        assertEquals(1, restored.notes.size)
        assertEquals(1, restored.tasks.size)

        val restoredNote = restored.notes[0]
        assertEquals(Note.TYPE_AUDIO, restoredNote.noteType)
        assertEquals(Note.CATEGORY_PERSONAL, restoredNote.category)
        assertNotNull(restoredNote.audioFilePath)

        val extractedFile = File(restoredNote.audioFilePath!!)
        assertTrue("Extracted audio file should exist", extractedFile.exists())
        assertEquals(restoreDir.absolutePath, extractedFile.parentFile?.absolutePath)
        assertArrayEquals(fakeAudioBytes, extractedFile.readBytes())
    }

    @Test
    fun parseBackupJson_invalidJson_returnsNull() {
        assertNull(BackupHelper.parseBackupJson("{ invalid json"))
    }
}
