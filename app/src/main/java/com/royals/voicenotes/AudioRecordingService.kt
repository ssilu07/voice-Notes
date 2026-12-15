package com.royals.voicenotes

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RecordingState(
    val isRecording: Boolean = false,
    val isPaused: Boolean = false,
    val elapsedMillis: Long = 0L,
    val maxAmplitude: Int = 0,
    val audioFilePath: String? = null
)

class AudioRecordingService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): AudioRecordingService = this@AudioRecordingService
    }

    private val binder = LocalBinder()
    private val handler = Handler(Looper.getMainLooper())

    private var mediaRecorder: MediaRecorder? = null
    private var recordingStartTime: Long = 0L
    private var pausedAccumulatedTime: Long = 0L
    private var pauseStartTime: Long = 0L
    private var lastNotificationSecond: Long = -1L

    private val _recordingState = MutableStateFlow(RecordingState())
    val recordingState: StateFlow<RecordingState> = _recordingState.asStateFlow()

    private val updateRunnable = object : Runnable {
        override fun run() {
            val state = _recordingState.value
            if (!state.isRecording) return

            if (!state.isPaused) {
                val elapsed = (System.currentTimeMillis() - recordingStartTime - pausedAccumulatedTime)
                    .coerceAtLeast(0L)
                val amp = try {
                    mediaRecorder?.maxAmplitude ?: 0
                } catch (_: Exception) {
                    0
                }
                _recordingState.value = state.copy(
                    elapsedMillis = elapsed,
                    maxAmplitude = amp
                )

                val seconds = elapsed / 1000L
                if (seconds != lastNotificationSecond) {
                    lastNotificationSecond = seconds
                    val statusText = getString(
                        R.string.recording_notification_active,
                        formatElapsed(elapsed)
                    )
                    NotificationHelper.updateRecordingNotification(this@AudioRecordingService, statusText)
                }
            }
            handler.postDelayed(this, Constants.TIMER_UPDATE_INTERVAL_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_NOT_STICKY
    }

    fun startRecording(): String? {
        if (_recordingState.value.isRecording) {
            return _recordingState.value.audioFilePath
        }

        return try {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val fileName = "voice_recording_$timestamp.m4a"
            val audioDir = File(getExternalFilesDir(null), "VoiceRecordings")
            if (!audioDir.exists()) {
                audioDir.mkdirs()
            }
            val filePath = File(audioDir, fileName).absolutePath

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setOutputFile(filePath)
                prepare()
                start()
            }
            mediaRecorder = recorder

            recordingStartTime = System.currentTimeMillis()
            pausedAccumulatedTime = 0L
            pauseStartTime = 0L
            lastNotificationSecond = 0L

            val initialStatus = getString(R.string.recording_notification_active, "00:00")
            val notification = NotificationHelper.buildRecordingNotification(this, initialStatus)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NotificationHelper.RECORDING_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NotificationHelper.RECORDING_NOTIFICATION_ID, notification)
            }

            _recordingState.value = RecordingState(
                isRecording = true,
                isPaused = false,
                elapsedMillis = 0L,
                maxAmplitude = 0,
                audioFilePath = filePath
            )
            handler.removeCallbacks(updateRunnable)
            handler.post(updateRunnable)

            Log.i(TAG, "Foreground audio recording started: $filePath")
            filePath
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start foreground recording", e)
            releaseMediaRecorder()
            stopForegroundCompat()
            null
        }
    }

    fun pauseRecording(): Boolean {
        val state = _recordingState.value
        if (!state.isRecording || state.isPaused) return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                mediaRecorder?.pause()
                pauseStartTime = System.currentTimeMillis()
                _recordingState.value = state.copy(isPaused = true, maxAmplitude = 0)
                val statusText = getString(
                    R.string.recording_notification_paused,
                    formatElapsed(state.elapsedMillis)
                )
                NotificationHelper.updateRecordingNotification(this, statusText)
                Log.i(TAG, "Foreground audio recording paused")
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pause recording", e)
            false
        }
    }

    fun resumeRecording(): Boolean {
        val state = _recordingState.value
        if (!state.isRecording || !state.isPaused) return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                mediaRecorder?.resume()
                pausedAccumulatedTime += (System.currentTimeMillis() - pauseStartTime)
                _recordingState.value = state.copy(isPaused = false)
                val statusText = getString(
                    R.string.recording_notification_active,
                    formatElapsed(state.elapsedMillis)
                )
                NotificationHelper.updateRecordingNotification(this, statusText)
                Log.i(TAG, "Foreground audio recording resumed")
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to resume recording", e)
            false
        }
    }

    fun stopRecording(): Pair<String?, Long> {
        val state = _recordingState.value
        val filePath = state.audioFilePath
        if (!state.isRecording) {
            return Pair(filePath, state.elapsedMillis)
        }

        if (state.isPaused) {
            pausedAccumulatedTime += (System.currentTimeMillis() - pauseStartTime)
        }
        val finalDuration = (System.currentTimeMillis() - recordingStartTime - pausedAccumulatedTime)
            .coerceAtLeast(0L)

        handler.removeCallbacks(updateRunnable)
        releaseMediaRecorder()
        stopForegroundCompat()

        _recordingState.value = RecordingState(
            isRecording = false,
            isPaused = false,
            elapsedMillis = finalDuration,
            maxAmplitude = 0,
            audioFilePath = filePath
        )

        stopSelf()
        Log.i(TAG, "Foreground audio recording stopped. Duration: ${finalDuration}ms")
        return Pair(filePath, finalDuration)
    }

    fun discardRecording(): Boolean {
        val filePath = _recordingState.value.audioFilePath
        if (_recordingState.value.isRecording) {
            stopRecording()
        }
        _recordingState.value = RecordingState()
        if (filePath != null) {
            val file = File(filePath)
            if (file.exists()) {
                return file.delete()
            }
        }
        return true
    }

    private fun releaseMediaRecorder() {
        try {
            mediaRecorder?.apply {
                try {
                    stop()
                } catch (e: Exception) {
                    Log.e(TAG, "Error stopping MediaRecorder", e)
                } finally {
                    release()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing MediaRecorder", e)
        }
        mediaRecorder = null
    }

    private fun stopForegroundCompat() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping foreground", e)
        }
    }

    private fun formatElapsed(millis: Long): String {
        val seconds = (millis / 1000) % 60
        val minutes = (millis / (1000 * 60)) % 60
        val hours = millis / (1000 * 60 * 60)
        return if (hours > 0) {
            String.format(Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        releaseMediaRecorder()
    }

    companion object {
        private const val TAG = "AudioRecordingService"
    }
}
