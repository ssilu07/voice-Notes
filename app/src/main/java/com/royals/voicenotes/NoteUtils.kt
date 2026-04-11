package com.royals.voicenotes

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.snackbar.Snackbar
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

object NoteUtils {

    /**
     * Shows a delete confirmation dialog for a note with undo support.
     * Audio files are only deleted after the undo window closes, preventing orphaned files.
     */
    fun showDeleteConfirmation(
        context: Context,
        note: Note,
        noteViewModel: NoteViewModel,
        snackbarRoot: View,
        tag: String = "NoteUtils"
    ) {
        val noteType = if (note.isAudioNote()) "audio recording" else "note"
        val displayType = noteType.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
        }

        AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.delete_dialog_title, displayType))
            .setMessage(context.getString(R.string.delete_dialog_message, note.title))
            .setPositiveButton(context.getString(R.string.action_delete)) { _, _ ->
                if (note.hasReminder()) ReminderHelper.cancelReminder(context, note.id)
                noteViewModel.delete(note)

                val snackbar = Snackbar.make(snackbarRoot, "$displayType deleted", Snackbar.LENGTH_LONG)
                    .setAction(context.getString(R.string.action_undo)) {
                        noteViewModel.insert(note)
                        // Restore the alarm if the note had an active reminder
                        if (note.hasReminder()) {
                            ReminderHelper.scheduleReminder(context, note, note.reminderTime!!)
                        }
                    }

                // Only delete audio file after snackbar dismisses WITHOUT undo
                snackbar.addCallback(object : Snackbar.Callback() {
                    override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                        if (event != DISMISS_EVENT_ACTION) {
                            deleteAudioFile(note, tag)
                        }
                    }
                })
                snackbar.show()
            }
            .setNegativeButton(context.getString(R.string.action_cancel), null)
            .show()
    }

    /**
     * Shows date + time picker to set or cancel a reminder for a note.
     * If a reminder is already active, first asks whether to change or remove it.
     */
    fun showReminderDialog(
        context: Context,
        note: Note,
        noteViewModel: NoteViewModel
    ) {
        if (note.hasReminder()) {
            // Already has an active reminder — offer change / remove options
            val fmt = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault())
            val current = fmt.format(java.util.Date(note.reminderTime!!))
            AlertDialog.Builder(context)
                .setTitle(context.getString(R.string.reminder_title))
                .setMessage(context.getString(R.string.reminder_set_info, current))
                .setPositiveButton(context.getString(R.string.reminder_change)) { _, _ ->
                    pickDateTime(context, note, noteViewModel)
                }
                .setNegativeButton(context.getString(R.string.reminder_remove)) { _, _ ->
                    ReminderHelper.cancelReminder(context, note.id)
                    noteViewModel.setReminder(note.id, null)
                    Toast.makeText(context, context.getString(R.string.reminder_removed), Toast.LENGTH_SHORT).show()
                }
                .setNeutralButton(context.getString(R.string.action_cancel), null)
                .show()
        } else {
            pickDateTime(context, note, noteViewModel)
        }
    }

    private fun pickDateTime(context: Context, note: Note, noteViewModel: NoteViewModel) {
        val now = Calendar.getInstance()

        DatePickerDialog(
            context,
            { _, year, month, day ->
                TimePickerDialog(
                    context,
                    { _, hour, minute ->
                        val cal = Calendar.getInstance().apply {
                            set(year, month, day, hour, minute, 0)
                            set(Calendar.MILLISECOND, 0)
                        }
                        if (cal.timeInMillis <= System.currentTimeMillis()) {
                            Toast.makeText(context, context.getString(R.string.reminder_past_error), Toast.LENGTH_SHORT).show()
                            return@TimePickerDialog
                        }
                        // Cancel any previous alarm before scheduling new one
                        ReminderHelper.cancelReminder(context, note.id)
                        ReminderHelper.scheduleReminder(context, note, cal.timeInMillis)
                        noteViewModel.setReminder(note.id, cal.timeInMillis)

                        val fmt = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault())
                        Toast.makeText(
                            context,
                            context.getString(R.string.reminder_set_success, fmt.format(cal.time)),
                            Toast.LENGTH_LONG
                        ).show()
                    },
                    now.get(Calendar.HOUR_OF_DAY),
                    now.get(Calendar.MINUTE),
                    false
                ).show()
            },
            now.get(Calendar.YEAR),
            now.get(Calendar.MONTH),
            now.get(Calendar.DAY_OF_MONTH)
        ).also { it.datePicker.minDate = System.currentTimeMillis() }
            .show()
    }

    /**
     * Safely deletes the audio file associated with a note.
     */
    fun deleteAudioFile(note: Note, tag: String = "NoteUtils") {
        if (note.isAudioNote() && note.audioFilePath != null) {
            val audioFile = File(note.audioFilePath)
            if (audioFile.exists() && !audioFile.delete()) {
                Log.e(tag, "Failed to delete audio file: ${note.audioFilePath}")
            }
        }
    }
}
