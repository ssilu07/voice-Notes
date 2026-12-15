package com.royals.voicenotes

import android.graphics.Paint
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.royals.voicenotes.databinding.ItemTaskBinding

class TasksAdapter(
    private val onCheckedChange: (Task, Boolean) -> Unit,
    private val onDelete: (Task) -> Unit
) : ListAdapter<Task, TasksAdapter.TaskViewHolder>(DiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TaskViewHolder {
        val binding = ItemTaskBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return TaskViewHolder(binding)
    }

    override fun onBindViewHolder(holder: TaskViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class TaskViewHolder(private val binding: ItemTaskBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(task: Task) {
            binding.tvTaskTitle.text = task.title

            // Detach listener before setting checked state to avoid unwanted triggers
            binding.cbTask.setOnCheckedChangeListener(null)
            binding.cbTask.isChecked = task.isCompleted

            updateTextStrikeThrough(task.isCompleted)

            binding.cbTask.setOnCheckedChangeListener { _, isChecked ->
                updateTextStrikeThrough(isChecked)
                onCheckedChange(task, isChecked)
            }

            binding.root.setOnClickListener {
                binding.cbTask.isChecked = !binding.cbTask.isChecked
            }

            binding.btnDeleteTask.setOnClickListener {
                onDelete(task)
            }
        }

        private fun updateTextStrikeThrough(isCompleted: Boolean) {
            if (isCompleted) {
                binding.tvTaskTitle.paintFlags =
                    binding.tvTaskTitle.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                binding.tvTaskTitle.setTextColor(
                    ContextCompat.getColor(binding.root.context, R.color.text_hint)
                )
            } else {
                binding.tvTaskTitle.paintFlags =
                    binding.tvTaskTitle.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
                binding.tvTaskTitle.setTextColor(
                    ContextCompat.getColor(binding.root.context, R.color.text_primary)
                )
            }
        }
    }

    class DiffCallback : DiffUtil.ItemCallback<Task>() {
        override fun areItemsTheSame(oldItem: Task, newItem: Task): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: Task, newItem: Task): Boolean =
            oldItem == newItem
    }
}
