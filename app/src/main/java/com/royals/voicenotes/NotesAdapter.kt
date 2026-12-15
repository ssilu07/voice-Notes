package com.royals.voicenotes

import android.content.res.ColorStateList
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.royals.voicenotes.databinding.ItemNoteBinding

class NotesAdapter(
    private val onDeleteClick: (Note) -> Unit,
    private val onEditClick: (Note) -> Unit,
    private val onShareClick: (Note) -> Unit,
    private val onExportClick: (Note) -> Unit,
    private val onPinClick: (Note) -> Unit = {},
    private val onReminderClick: (Note) -> Unit = {}
) : ListAdapter<Note, NotesAdapter.NoteViewHolder>(NoteDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NoteViewHolder {
        val binding = ItemNoteBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return NoteViewHolder(binding)
    }

    override fun onBindViewHolder(holder: NoteViewHolder, position: Int) {
        val note = getItem(position)
        if (note != null) {
            holder.bind(note)
        }
    }

    override fun submitList(list: List<Note>?) {
        super.submitList(if (list != null) ArrayList(list) else null)
    }

    inner class NoteViewHolder(private val binding: ItemNoteBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(note: Note) {
            try {
                val context = binding.root.context

                binding.tvNoteTitle.text = note.title
                val spannedContent = RichTextHelper.fromHtml(note.content)
                binding.tvNoteContent.text = spannedContent
                binding.tvNoteTimestamp.text = note.timestamp

                val plainContent = spannedContent.toString().trim()
                val wordCount = if (plainContent.isBlank()) 0
                else plainContent.split(WHITESPACE_REGEX).size
                binding.tvWordCount.text = if (wordCount == 1) "1 word" else "$wordCount words"

                // Category badge + dot tint
                bindCategoryBadge(note.category)

                // Audio badge for audio recordings
                binding.badgeAudio.visibility = if (note.isAudioNote()) View.VISIBLE else View.GONE

                // Active reminder indicator
                binding.badgeReminder.visibility = if (note.hasReminder()) View.VISIBLE else View.GONE

                // Pin button state
                setPinColor(note.isPinned)
                binding.btnPin.setOnClickListener {
                    setPinColor(!note.isPinned)
                    onPinClick(note)
                }

                // Overflow menu for Edit, Reminder, Share, Export, Delete
                binding.btnMore.setOnClickListener { anchor ->
                    val popup = PopupMenu(context, anchor)
                    popup.menuInflater.inflate(R.menu.note_item_menu, popup.menu)
                    popup.menu.findItem(R.id.action_note_reminder)?.title =
                        if (note.hasReminder()) "Edit Reminder" else "Set Reminder"
                    popup.setOnMenuItemClickListener { item ->
                        when (item.itemId) {
                            R.id.action_note_edit -> {
                                onEditClick(note)
                                true
                            }
                            R.id.action_note_reminder -> {
                                onReminderClick(note)
                                true
                            }
                            R.id.action_note_share -> {
                                onShareClick(note)
                                true
                            }
                            R.id.action_note_export -> {
                                onExportClick(note)
                                true
                            }
                            R.id.action_note_delete -> {
                                onDeleteClick(note)
                                true
                            }
                            else -> false
                        }
                    }
                    popup.show()
                }

                // Card click opens note
                binding.root.setOnClickListener { onEditClick(note) }

            } catch (e: Exception) {
                Log.e("NotesAdapter", "Error binding note: ${note.id}", e)
            }
        }

        private fun bindCategoryBadge(category: String) {
            val context = binding.root.context
            val (label, bgColorRes, textColorRes) = when (category.lowercase()) {
                Note.CATEGORY_WORK -> Triple(
                    context.getString(R.string.category_work),
                    R.color.card_orange_bg,
                    R.color.card_orange_text
                )
                Note.CATEGORY_PERSONAL -> Triple(
                    context.getString(R.string.category_personal),
                    R.color.card_green_bg,
                    R.color.card_green_text
                )
                Note.CATEGORY_IDEAS -> Triple(
                    context.getString(R.string.category_ideas),
                    R.color.card_purple_bg,
                    R.color.card_purple_text
                )
                else -> Triple(
                    context.getString(R.string.category_general),
                    R.color.card_blue_bg,
                    R.color.card_blue_text
                )
            }
            val bgColor = ContextCompat.getColor(context, bgColorRes)
            val textColor = ContextCompat.getColor(context, textColorRes)
            binding.tvCategoryBadge.text = label
            binding.tvCategoryBadge.setTextColor(textColor)
            binding.badgeCategory.backgroundTintList = ColorStateList.valueOf(bgColor)
            binding.viewCategoryDot.backgroundTintList = ColorStateList.valueOf(textColor)
        }

        private fun setPinColor(isPinned: Boolean) {
            val context = binding.root.context
            val tintColor = ContextCompat.getColor(
                context,
                if (isPinned) R.color.secondary_500 else R.color.text_hint
            )
            ImageViewCompat.setImageTintList(binding.btnPin, ColorStateList.valueOf(tintColor))
        }
    }

    class NoteDiffCallback : DiffUtil.ItemCallback<Note>() {
        override fun areItemsTheSame(oldItem: Note, newItem: Note): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: Note, newItem: Note): Boolean =
            oldItem == newItem
    }

    companion object {
        private val WHITESPACE_REGEX = "\\s+".toRegex()
    }
}
