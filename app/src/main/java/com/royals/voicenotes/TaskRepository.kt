package com.royals.voicenotes

import androidx.lifecycle.LiveData

class TaskRepository(private val taskDao: TaskDao) {
    val allTasks: LiveData<List<Task>> = taskDao.getAllTasks()

    suspend fun getAllTasksList(): List<Task> = taskDao.getAllTasksList()

    suspend fun insert(task: Task): Long = taskDao.insert(task)

    suspend fun update(task: Task): Int = taskDao.update(task)

    suspend fun delete(task: Task): Int = taskDao.delete(task)

    suspend fun deleteCompletedTasks(): Int = taskDao.deleteCompletedTasks()
}
