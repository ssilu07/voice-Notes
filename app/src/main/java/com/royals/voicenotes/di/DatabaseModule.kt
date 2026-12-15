package com.royals.voicenotes.di

import android.content.Context
import com.royals.voicenotes.NoteDao
import com.royals.voicenotes.NoteDatabase
import com.royals.voicenotes.NoteRepository
import com.royals.voicenotes.TaskDao
import com.royals.voicenotes.TaskRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideNoteDatabase(@ApplicationContext context: Context): NoteDatabase {
        return NoteDatabase.getDatabase(context)
    }

    @Provides
    @Singleton
    fun provideNoteDao(database: NoteDatabase): NoteDao {
        return database.noteDao()
    }

    @Provides
    @Singleton
    fun provideNoteRepository(
        noteDao: NoteDao,
        @ApplicationContext context: Context
    ): NoteRepository {
        return NoteRepository(noteDao, context)
    }

    @Provides
    @Singleton
    fun provideTaskDao(database: NoteDatabase): TaskDao {
        return database.taskDao()
    }

    @Provides
    @Singleton
    fun provideTaskRepository(taskDao: TaskDao): TaskRepository {
        return TaskRepository(taskDao)
    }
}
