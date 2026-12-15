package com.royals.voicenotes.fragments

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import kotlinx.coroutines.launch
import com.google.android.material.snackbar.Snackbar
import com.royals.voicenotes.Constants
import com.royals.voicenotes.Note
import com.royals.voicenotes.NoteUtils
import com.royals.voicenotes.NoteViewModel
import com.royals.voicenotes.R
import com.royals.voicenotes.ReminderHelper
import com.royals.voicenotes.RichTextHelper
import com.royals.voicenotes.Task
import com.royals.voicenotes.TaskViewModel
import com.royals.voicenotes.TextAnalyzer
import com.royals.voicenotes.databinding.FragmentViewNoteBinding
import dagger.hilt.android.AndroidEntryPoint
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@AndroidEntryPoint
class ViewNoteFragment : Fragment() {

    private var _binding: FragmentViewNoteBinding? = null
    private val binding get() = _binding!!

    private val noteViewModel: NoteViewModel by activityViewModels()
    private val taskViewModel: TaskViewModel by activityViewModels()
    private var currentNote: Note? = null
    private var isEditMode = false
    private var originalContent: String = ""  // For undo support
    private var selectedCategory: String = Note.CATEGORY_GENERAL
    private var originalCategory: String = Note.CATEGORY_GENERAL
    private var restoredUnsavedContent: String? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentViewNoteBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        savedInstanceState?.let { state ->
            isEditMode = state.getBoolean(KEY_IS_EDIT_MODE, false)
            originalContent = state.getString(KEY_ORIGINAL_CONTENT, "")
            restoredUnsavedContent = state.getString(KEY_UNSAVED_CONTENT, null)
        }

        // Get note ID from arguments
        val noteId = arguments?.getInt("noteId", -1) ?: -1
        if (noteId != -1) {
            loadNote(noteId)
        } else {
            Toast.makeText(requireContext(), getString(R.string.error_loading_note), Toast.LENGTH_SHORT).show()
            findNavController().navigateUp()
        }

        setupCategoryChips()
        setupClickListeners()
        setupFormattingToolbar()
        if (isEditMode) {
            applyEditModeUi(true)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_IS_EDIT_MODE, isEditMode)
        outState.putString(KEY_ORIGINAL_CONTENT, originalContent)
        if (isEditMode && _binding != null) {
            outState.putString(KEY_UNSAVED_CONTENT, RichTextHelper.toHtml(binding.etNoteContent.text))
        }
    }

    private fun loadNote(noteId: Int) {
        noteViewModel.allNotes.observe(viewLifecycleOwner) { notes ->
            val found = notes.find { it.id == noteId }
            if (found != null) {
                currentNote = found
                displayNote(found)
            } else {
                // Fallback for archived notes (not in allNotes)
                viewLifecycleOwner.lifecycleScope.launch {
                    val archivedNote = noteViewModel.getNoteById(noteId)
                    if (archivedNote != null && _binding != null) {
                        currentNote = archivedNote
                        displayNote(archivedNote)
                    }
                }
            }
        }
    }

    private fun displayNote(note: Note) {
        binding.apply {
            tvNoteTitle.text = note.title
            tvTimestamp.text = note.timestamp

            // Show reminder info if set
            if (note.hasReminder()) {
                val dateFormat = SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault())
                tvReminderInfo.text = getString(R.string.reminder_set_info, dateFormat.format(Date(note.reminderTime!!)))
                tvReminderInfo.visibility = View.VISIBLE
            } else {
                tvReminderInfo.visibility = View.GONE
            }

            // Show current category
            if (!isEditMode) {
                selectedCategory = note.category
                selectCategoryChip(note.category)
            }

            if (isEditMode) {
                restoredUnsavedContent?.let { unsavedHtml ->
                    etNoteContent.setText(RichTextHelper.fromHtml(unsavedHtml))
                    restoredUnsavedContent = null
                }
                applyEditModeUi(true)
            } else {
                if (note.isTextNote()) {
                    etNoteContent.setText(RichTextHelper.fromHtml(note.content))
                } else {
                    etNoteContent.setText(note.content)
                }
                applyEditModeUi(false)
            }
        }
    }

    private fun setupCategoryChips() {
        binding.chipGroupCategory.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedCategory = when (checkedIds.firstOrNull()) {
                R.id.chipCategoryWork -> Note.CATEGORY_WORK
                R.id.chipCategoryPersonal -> Note.CATEGORY_PERSONAL
                R.id.chipCategoryIdeas -> Note.CATEGORY_IDEAS
                else -> Note.CATEGORY_GENERAL
            }
        }
    }

    private fun selectCategoryChip(category: String) {
        val chipId = when (category) {
            Note.CATEGORY_WORK -> R.id.chipCategoryWork
            Note.CATEGORY_PERSONAL -> R.id.chipCategoryPersonal
            Note.CATEGORY_IDEAS -> R.id.chipCategoryIdeas
            else -> R.id.chipCategoryGeneral
        }
        binding.chipGroupCategory.check(chipId)
    }

    private fun applyEditModeUi(editing: Boolean) {
        binding.apply {
            etNoteContent.isEnabled = editing
            etNoteContent.isFocusable = editing
            etNoteContent.isFocusableInTouchMode = editing
            chipCategoryGeneral.isEnabled = editing
            chipCategoryWork.isEnabled = editing
            chipCategoryPersonal.isEnabled = editing
            chipCategoryIdeas.isEnabled = editing
            btnEdit.setImageResource(if (editing) R.drawable.ic_save else R.drawable.ic_edit)
            formattingToolbar.visibility = if (editing) View.VISIBLE else View.GONE
            if (editing) {
                etNoteContent.requestFocus()
            }
        }
    }

    private fun setupFormattingToolbar() {
        binding.btnBold.setOnClickListener {
            RichTextHelper.toggleBold(binding.etNoteContent)
        }
        binding.btnItalic.setOnClickListener {
            RichTextHelper.toggleItalic(binding.etNoteContent)
        }
        binding.btnUnderline.setOnClickListener {
            RichTextHelper.toggleUnderline(binding.etNoteContent)
        }
        binding.btnBulletList.setOnClickListener {
            RichTextHelper.insertBulletList(binding.etNoteContent)
        }
    }

    private fun setupClickListeners() {
        binding.btnBack.setOnClickListener {
            if (isEditMode) {
                showDiscardChangesDialog()
            } else {
                findNavController().navigateUp()
            }
        }

        binding.btnEdit.setOnClickListener {
            if (isEditMode) {
                saveNote()
            } else {
                enableEditMode()
            }
        }

        binding.btnDelete.setOnClickListener {
            showDeleteConfirmation()
        }

        binding.btnReminder.setOnClickListener {
            showReminderPicker()
        }

        binding.btnExtractTasks.setOnClickListener {
            extractTasksFromNote()
        }
    }

    private fun enableEditMode() {
        isEditMode = true
        originalContent = RichTextHelper.toHtml(binding.etNoteContent.text)
        originalCategory = selectedCategory
        applyEditModeUi(true)
    }

    private fun saveNote() {
        val plainText = binding.etNoteContent.text.toString().trim()

        if (plainText.isEmpty()) {
            Toast.makeText(requireContext(), getString(R.string.note_content_empty), Toast.LENGTH_SHORT).show()
            return
        }

        val formattedContent = RichTextHelper.toHtml(binding.etNoteContent.text)

        currentNote?.let { note ->
            val currentTime = SimpleDateFormat("MMM dd, yyyy - HH:mm", Locale.getDefault()).format(
                Date()
            )
            val updatedTitle = if (plainText.length > Constants.MAX_TITLE_LENGTH)
                plainText.substring(0, Constants.MAX_TITLE_LENGTH) + "..."
            else
                plainText

            val updatedNote = note.copy(
                title = updatedTitle,
                content = formattedContent,
                timestamp = currentTime,
                category = selectedCategory
            )

            noteViewModel.update(updatedNote)

            // Undo support — restore original content if user taps Undo
            val previousNote = note.copy()
            Snackbar.make(binding.root, getString(R.string.note_updated), Snackbar.LENGTH_LONG)
                .setAction(getString(R.string.action_undo)) {
                    noteViewModel.update(previousNote)
                }
                .show()

            isEditMode = false
            binding.btnEdit.setImageResource(R.drawable.ic_edit)
            binding.etNoteContent.isEnabled = false
            binding.etNoteContent.isFocusable = false
            binding.formattingToolbar.visibility = View.GONE

            findNavController().navigateUp()
        }
    }

    private fun showReminderPicker() {
        currentNote?.let { note ->
            if (note.hasReminder()) {
                // Show option to remove or change reminder
                AlertDialog.Builder(requireContext())
                    .setTitle(getString(R.string.reminder_title))
                    .setItems(arrayOf(
                        getString(R.string.reminder_change),
                        getString(R.string.reminder_remove)
                    )) { _, which ->
                        when (which) {
                            0 -> pickDateTime()
                            1 -> removeReminder()
                        }
                    }
                    .setNegativeButton(getString(R.string.action_cancel), null)
                    .show()
            } else {
                pickDateTime()
            }
        }
    }

    private fun pickDateTime() {
        val calendar = Calendar.getInstance()

        DatePickerDialog(
            requireContext(),
            { _, year, month, dayOfMonth ->
                calendar.set(Calendar.YEAR, year)
                calendar.set(Calendar.MONTH, month)
                calendar.set(Calendar.DAY_OF_MONTH, dayOfMonth)

                TimePickerDialog(
                    requireContext(),
                    { _, hourOfDay, minute ->
                        calendar.set(Calendar.HOUR_OF_DAY, hourOfDay)
                        calendar.set(Calendar.MINUTE, minute)
                        calendar.set(Calendar.SECOND, 0)

                        val reminderTime = calendar.timeInMillis
                        if (reminderTime <= System.currentTimeMillis()) {
                            Toast.makeText(requireContext(), getString(R.string.reminder_past_error), Toast.LENGTH_SHORT).show()
                            return@TimePickerDialog
                        }

                        setReminder(reminderTime)
                    },
                    calendar.get(Calendar.HOUR_OF_DAY),
                    calendar.get(Calendar.MINUTE),
                    true
                ).show()
            },
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH),
            calendar.get(Calendar.DAY_OF_MONTH)
        ).apply {
            datePicker.minDate = System.currentTimeMillis()
        }.show()
    }

    private fun setReminder(reminderTime: Long) {
        currentNote?.let { note ->
            noteViewModel.setReminder(note.id, reminderTime)
            ReminderHelper.scheduleReminder(requireContext(), note, reminderTime)

            val dateFormat = SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault())
            Toast.makeText(
                requireContext(),
                getString(R.string.reminder_set_success, dateFormat.format(Date(reminderTime))),
                Toast.LENGTH_LONG
            ).show()

            binding.tvReminderInfo.text = getString(R.string.reminder_set_info, dateFormat.format(Date(reminderTime)))
            binding.tvReminderInfo.visibility = View.VISIBLE
        }
    }

    private fun removeReminder() {
        currentNote?.let { note ->
            noteViewModel.setReminder(note.id, null)
            ReminderHelper.cancelReminder(requireContext(), note.id)
            binding.tvReminderInfo.visibility = View.GONE
            Toast.makeText(requireContext(), getString(R.string.reminder_removed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showDiscardChangesDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.discard_changes_title))
            .setMessage(getString(R.string.discard_changes_message))
            .setPositiveButton(getString(R.string.action_discard)) { _, _ ->
                // Restore original content and category before navigating back
                binding.etNoteContent.setText(RichTextHelper.fromHtml(originalContent))
                selectedCategory = originalCategory
                selectCategoryChip(originalCategory)
                isEditMode = false
                applyEditModeUi(false)
                binding.formattingToolbar.visibility = View.GONE
                findNavController().navigateUp()
            }
            .setNegativeButton(getString(R.string.action_cancel), null)
            .show()
    }

    private fun showDeleteConfirmation() {
        currentNote?.let { note ->
            AlertDialog.Builder(requireContext())
                .setTitle(getString(R.string.action_delete))
                .setMessage(getString(R.string.delete_dialog_message, note.title))
                .setPositiveButton(getString(R.string.action_delete)) { _, _ ->
                    NoteUtils.deleteAudioFile(note, "ViewNoteFragment")
                    noteViewModel.delete(note)
                    Toast.makeText(requireContext(), getString(R.string.note_deleted), Toast.LENGTH_SHORT).show()
                    findNavController().navigateUp()
                }
                .setNegativeButton(getString(R.string.action_cancel), null)
                .show()
        }
    }

    private fun extractTasksFromNote() {
        val content = binding.etNoteContent.text.toString().trim()
        val title = binding.tvNoteTitle.text.toString().trim()

        if (content.isEmpty() && title.isEmpty()) {
            Toast.makeText(requireContext(), "Note is empty", Toast.LENGTH_SHORT).show()
            return
        }

        val fullText = if (content.isNotEmpty()) "$title\n$content" else title
        val extractedTasks = TextAnalyzer.extractActionItems(fullText)

        if (extractedTasks.isEmpty()) {
            AlertDialog.Builder(requireContext())
                .setTitle("Create Task")
                .setMessage("No explicit action items found in text. Would you like to create a task from this note's title?")
                .setPositiveButton("Create") { _, _ ->
                    val taskTitle = if (title.isNotEmpty()) title else content.take(50)
                    taskViewModel.insert(Task(title = taskTitle))
                    Snackbar.make(binding.root, "Task created: $taskTitle", Snackbar.LENGTH_LONG)
                        .setAction("View Tasks") {
                            findNavController().navigate(R.id.nav_tasks)
                        }.show()
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        val checkedItems = BooleanArray(extractedTasks.size) { true }
        val itemsArray = extractedTasks.toTypedArray()

        AlertDialog.Builder(requireContext())
            .setTitle("Extracted Tasks (${extractedTasks.size})")
            .setMultiChoiceItems(itemsArray, checkedItems) { _, which, isChecked ->
                checkedItems[which] = isChecked
            }
            .setPositiveButton("Add Selected") { _, _ ->
                var addedCount = 0
                for (i in checkedItems.indices) {
                    if (checkedItems[i]) {
                        taskViewModel.insert(Task(title = itemsArray[i]))
                        addedCount++
                    }
                }
                if (addedCount > 0) {
                    Snackbar.make(binding.root, "$addedCount task(s) added", Snackbar.LENGTH_LONG)
                        .setAction("View Tasks") {
                            findNavController().navigate(R.id.nav_tasks)
                        }.show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val KEY_IS_EDIT_MODE = "key_is_edit_mode"
        private const val KEY_ORIGINAL_CONTENT = "key_original_content"
        private const val KEY_UNSAVED_CONTENT = "key_unsaved_content"
    }
}
