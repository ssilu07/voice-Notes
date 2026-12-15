package com.royals.voicenotes

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class BackupData(
    val notes: List<Note>,
    val tasks: List<Task> = emptyList(),
    val version: Int = BackupHelper.BACKUP_VERSION
)

object BackupHelper {

    private const val TAG = "BackupHelper"
    const val BACKUP_VERSION = 2
    const val BACKUP_JSON_ENTRY = "backup.json"
    const val AUDIO_DIR_PREFIX = "audio/"

    private fun logInfo(msg: String) {
        try {
            Log.i(TAG, msg)
        } catch (_: Throwable) {
            // Safe no-op in JVM unit tests where android.util.Log is not mocked
        }
    }

    private fun logError(msg: String, t: Throwable) {
        try {
            Log.e(TAG, msg, t)
        } catch (_: Throwable) {
            // Safe no-op in JVM unit tests
        }
    }

    /**
     * Exports all notes (including archived and reminders), tasks, and referenced audio files
     * into a single .zip archive saved to Downloads.
     */
    fun exportBackup(
        context: Context,
        notes: List<Note>,
        tasks: List<Task> = emptyList()
    ): Boolean {
        return try {
            val fileName = "voicenotes_backup_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())}.zip"

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val contentValues = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                    ?: return false
                context.contentResolver.openOutputStream(uri)?.use { os ->
                    writeBackupZip(os, notes, tasks)
                } ?: return false
            } else {
                @Suppress("DEPRECATION")
                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!downloadsDir.exists()) downloadsDir.mkdirs()
                val file = File(downloadsDir, fileName)
                FileOutputStream(file).use { os ->
                    writeBackupZip(os, notes, tasks)
                }
            }

            logInfo("Backup ZIP created: $fileName with ${notes.size} notes and ${tasks.size} tasks")
            true
        } catch (e: Exception) {
            logError("Failed to create backup", e)
            false
        }
    }

    /**
     * Writes the v2 ZIP backup (backup.json + audio/<filename>) to the given OutputStream.
     */
    fun writeBackupZip(
        outputStream: OutputStream,
        notes: List<Note>,
        tasks: List<Task> = emptyList()
    ) {
        // Map each unique existing audio file path to a unique relative filename inside audio/
        val audioFileMap = linkedMapOf<String, String>()
        val usedNames = mutableSetOf<String>()
        notes.forEach { note ->
            val path = note.audioFilePath
            if (!path.isNullOrEmpty() && !audioFileMap.containsKey(path)) {
                val file = File(path)
                if (file.exists() && file.isFile) {
                    var candidate = file.name
                    var counter = 1
                    while (usedNames.contains(candidate)) {
                        val base = file.nameWithoutExtension
                        val ext = file.extension
                        candidate = if (ext.isNotEmpty()) "${base}_$counter.$ext" else "${base}_$counter"
                        counter++
                    }
                    usedNames.add(candidate)
                    audioFileMap[path] = candidate
                }
            }
        }

        val jsonContent = serializeBackupJson(notes, tasks, audioFileMap)

        ZipOutputStream(outputStream).use { zos ->
            // 1. Write backup.json
            zos.putNextEntry(ZipEntry(BACKUP_JSON_ENTRY))
            zos.write(jsonContent.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 2. Write each audio file under audio/<filename>
            audioFileMap.forEach { (sourcePath, relativeName) ->
                val audioFile = File(sourcePath)
                if (audioFile.exists() && audioFile.isFile) {
                    zos.putNextEntry(ZipEntry("$AUDIO_DIR_PREFIX$relativeName"))
                    audioFile.inputStream().use { input ->
                        input.copyTo(zos)
                    }
                    zos.closeEntry()
                }
            }
        }
    }

    /**
     * Serializes notes and tasks into the v2 backup JSON schema.
     */
    fun serializeBackupJson(
        notes: List<Note>,
        tasks: List<Task> = emptyList(),
        audioFileMap: Map<String, String> = emptyMap()
    ): String {
        val notesArray = JSONArray()
        notes.forEach { note ->
            val audioFileName = note.audioFilePath?.let { path ->
                audioFileMap[path] ?: File(path).name.takeIf { path.isNotEmpty() }
            } ?: ""

            val obj = JSONObject().apply {
                put("title", note.title)
                put("content", note.content)
                put("timestamp", note.timestamp)
                put("noteType", note.noteType)
                put("audioFilePath", note.audioFilePath ?: "")
                put("audioFileName", audioFileName)
                put("isPinned", note.isPinned)
                put("category", note.category)
                put("isArchived", note.isArchived)
                put("reminderTime", note.reminderTime ?: JSONObject.NULL)
            }
            notesArray.put(obj)
        }

        val tasksArray = JSONArray()
        tasks.forEach { task ->
            val obj = JSONObject().apply {
                put("title", task.title)
                put("isCompleted", task.isCompleted)
                put("createdAt", task.createdAt)
            }
            tasksArray.put(obj)
        }

        val backupJson = JSONObject().apply {
            put("version", BACKUP_VERSION)
            put("exportDate", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date()))
            put("notesCount", notes.size)
            put("tasksCount", tasks.size)
            put("notes", notesArray)
            put("tasks", tasksArray)
        }
        return backupJson.toString(2)
    }

    /**
     * Restores a backup from either a v2 .zip archive (extracting audio files into
     * context.getExternalFilesDir(null)/VoiceRecordings/) or a legacy v1/v2 plain .json file.
     */
    fun restoreBackup(context: Context, inputStream: InputStream): BackupData? {
        val audioDir = File(context.getExternalFilesDir(null), "VoiceRecordings")
        return restoreBackupFromStream(inputStream, audioDir)
    }

    /**
     * Core stream parser supporting both ZIP and plain JSON backups.
     * Extracted for direct JVM unit testability.
     */
    fun restoreBackupFromStream(inputStream: InputStream, audioOutputDir: File?): BackupData? {
        return try {
            val bytes = inputStream.readBytes()
            if (bytes.isEmpty()) return null

            if (isZipBytes(bytes)) {
                parseZipBackup(bytes, audioOutputDir)
            } else {
                val jsonString = String(bytes, Charsets.UTF_8)
                parseBackupJson(jsonString, restoredAudioDir = null)
            }
        } catch (e: Exception) {
            logError("Failed to restore backup", e)
            null
        }
    }

    /**
     * Backward-compatible parser for plain JSON InputStreams.
     */
    fun parseBackup(inputStream: InputStream): BackupData? {
        return restoreBackupFromStream(inputStream, audioOutputDir = null)
    }

    private fun isZipBytes(bytes: ByteArray): Boolean {
        return bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte() || bytes[2] == 0x07.toByte()) &&
            (bytes[3] == 0x04.toByte() || bytes[3] == 0x06.toByte() || bytes[3] == 0x08.toByte())
    }

    private fun parseZipBackup(bytes: ByteArray, audioOutputDir: File?): BackupData? {
        var jsonString: String? = null
        val extractedAudioFiles = mutableMapOf<String, File>()

        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val entryName = entry.name
                if (!entry.isDirectory) {
                    when {
                        entryName == BACKUP_JSON_ENTRY -> {
                            jsonString = zis.readBytes().toString(Charsets.UTF_8)
                        }
                        entryName.startsWith(AUDIO_DIR_PREFIX) && audioOutputDir != null -> {
                            val safeName = File(entryName).name
                            if (safeName.isNotEmpty() && safeName != "." && safeName != "..") {
                                if (!audioOutputDir.exists()) audioOutputDir.mkdirs()
                                val outFile = File(audioOutputDir, safeName)
                                FileOutputStream(outFile).use { fos ->
                                    zis.copyTo(fos)
                                }
                                extractedAudioFiles[safeName] = outFile
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val json = jsonString ?: return null
        return parseBackupJson(json, audioOutputDir, extractedAudioFiles)
    }

    /**
     * Parses both v1 (notes-only) and v2 (notes + archived + reminders + audioFileName + tasks) JSON.
     */
    fun parseBackupJson(
        jsonString: String,
        restoredAudioDir: File? = null,
        extractedAudioFiles: Map<String, File> = emptyMap()
    ): BackupData? {
        return try {
            val jsonObject = JSONObject(jsonString)
            val version = jsonObject.optInt("version", 1)
            val notesArray = jsonObject.optJSONArray("notes") ?: JSONArray()

            val notes = mutableListOf<Note>()
            for (i in 0 until notesArray.length()) {
                val obj = notesArray.getJSONObject(i)
                val audioFileName = obj.optString("audioFileName", "")
                val originalAudioPath = obj.optString("audioFilePath", "").ifEmpty { null }

                val resolvedAudioPath = when {
                    audioFileName.isNotEmpty() && extractedAudioFiles.containsKey(audioFileName) ->
                        extractedAudioFiles[audioFileName]?.absolutePath
                    audioFileName.isNotEmpty() && restoredAudioDir != null ->
                        File(restoredAudioDir, audioFileName).absolutePath
                    else -> originalAudioPath
                }

                val reminderTime = if (obj.has("reminderTime") && !obj.isNull("reminderTime")) {
                    obj.optLong("reminderTime", -1L).takeIf { it > 0L }
                } else {
                    null
                }

                val note = Note(
                    id = 0, // New ID will be auto-generated on insert
                    title = obj.getString("title"),
                    content = obj.getString("content"),
                    timestamp = obj.getString("timestamp"),
                    noteType = obj.optString("noteType", Note.TYPE_TEXT),
                    audioFilePath = resolvedAudioPath,
                    isPinned = obj.optBoolean("isPinned", false),
                    category = obj.optString("category", Note.CATEGORY_GENERAL),
                    isArchived = obj.optBoolean("isArchived", false),
                    reminderTime = reminderTime
                )
                notes.add(note)
            }

            val tasks = mutableListOf<Task>()
            val tasksArray = jsonObject.optJSONArray("tasks")
            if (tasksArray != null) {
                for (i in 0 until tasksArray.length()) {
                    val obj = tasksArray.getJSONObject(i)
                    val task = Task(
                        id = 0,
                        title = obj.getString("title"),
                        isCompleted = obj.optBoolean("isCompleted", false),
                        createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                    )
                    tasks.add(task)
                }
            }

            logInfo("Parsed backup v$version: ${notes.size} notes, ${tasks.size} tasks")
            BackupData(notes = notes, tasks = tasks, version = version)
        } catch (e: Exception) {
            logError("Failed to parse backup JSON", e)
            null
        }
    }
}
