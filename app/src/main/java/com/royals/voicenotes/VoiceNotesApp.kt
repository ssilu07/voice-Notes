package com.royals.voicenotes

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@HiltAndroidApp
class VoiceNotesApp : Application() {

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createNotificationChannel(this)

        // Pre-warm the SQLite connection so the first Room query doesn't pay the
        // file-open overhead on top of its own setup cost.
        CoroutineScope(Dispatchers.IO).launch {
            NoteDatabase.getDatabase(applicationContext).openHelper.readableDatabase
        }
    }
}
