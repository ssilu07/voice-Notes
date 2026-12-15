package com.royals.voicenotes

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class TaskViewModel @Inject constructor(
    private val repository: TaskRepository
) : ViewModel() {

    val allTasks: LiveData<List<Task>> = repository.allTasks

    private val _voiceTaskRequested = MutableLiveData<Event<Unit>>()
    val voiceTaskRequested: LiveData<Event<Unit>> = _voiceTaskRequested

    fun requestVoiceTask() {
        _voiceTaskRequested.value = Event(Unit)
    }

    fun insert(task: Task) = viewModelScope.launch(Dispatchers.IO) {
        repository.insert(task)
    }

    fun update(task: Task) = viewModelScope.launch(Dispatchers.IO) {
        repository.update(task)
    }

    fun delete(task: Task) = viewModelScope.launch(Dispatchers.IO) {
        repository.delete(task)
    }

    fun deleteCompletedTasks() = viewModelScope.launch(Dispatchers.IO) {
        repository.deleteCompletedTasks()
    }

    suspend fun getAllTasksList(): List<Task> = withContext(Dispatchers.IO) {
        repository.getAllTasksList()
    }

    suspend fun insertDirect(task: Task): Long = withContext(Dispatchers.IO) {
        repository.insert(task)
    }
}
