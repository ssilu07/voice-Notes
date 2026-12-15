package com.royals.voicenotes

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Provides an interactive dialog to transcribe an audio recording into a text Note.
 * - On Android 13+ (API 33+), supports decoding the .m4a audio into a PCM ParcelFileDescriptor
 *   stream for SpeechRecognizer EXTRA_AUDIO_SOURCE, with graceful fallback on unsupported devices.
 * - On all API levels, supports live microphone dictation (using the saved voice language)
 *   as well as direct manual editing before saving as a new text Note.
 */
object AudioTranscribeHelper {

    private const val TAG = "AudioTranscribeHelper"

    fun showTranscribeDialog(
        context: Context,
        audioFilePath: String?,
        sourceTitle: String,
        category: String,
        onTextNoteCreated: (Note) -> Unit
    ) {
        val language = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(Constants.KEY_VOICE_LANGUAGE, Constants.DEFAULT_VOICE_LANGUAGE)
            ?: Constants.DEFAULT_VOICE_LANGUAGE

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padH = (20 * context.resources.displayMetrics.density).toInt()
            val padV = (12 * context.resources.displayMetrics.density).toInt()
            setPadding(padH, padV, padH, padV)
        }

        val tvStatus = TextView(context).apply {
            text = context.getString(R.string.transcribe_status_ready)
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        }
        container.addView(tvStatus)

        val etTranscript = EditText(context).apply {
            hint = context.getString(R.string.transcribe_hint)
            minLines = 5
            maxLines = 10
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            val topMargin = (12 * context.resources.displayMetrics.density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                this.topMargin = topMargin
            }
        }
        container.addView(etTranscript)

        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            val topMargin = (12 * context.resources.displayMetrics.density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                this.topMargin = topMargin
            }
        }

        val btnAutoTranscribe = Button(context).apply {
            text = context.getString(R.string.transcribe_btn_auto)
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (8 * context.resources.displayMetrics.density).toInt()
            }
        }

        val btnDictate = Button(context).apply {
            text = context.getString(R.string.transcribe_btn_dictate)
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        controlsRow.addView(btnAutoTranscribe)
        controlsRow.addView(btnDictate)
        container.addView(controlsRow)

        var speechRecognizer: SpeechRecognizer? = null
        var isListening = false
        var stableText = ""
        var activePipeRead: ParcelFileDescriptor? = null
        var activePipeWrite: ParcelFileDescriptor? = null
        val mainHandler = Handler(Looper.getMainLooper())

        fun stopActiveRecognition() {
            isListening = false
            try {
                speechRecognizer?.stopListening()
                speechRecognizer?.destroy()
            } catch (_: Exception) {}
            speechRecognizer = null
            try { activePipeWrite?.close() } catch (_: Exception) {}
            try { activePipeRead?.close() } catch (_: Exception) {}
            activePipeWrite = null
            activePipeRead = null
            btnDictate.text = context.getString(R.string.transcribe_btn_dictate)
            btnAutoTranscribe.isEnabled = true
        }

        fun startLiveDictation() {
            if (isListening) {
                stopActiveRecognition()
                tvStatus.text = context.getString(R.string.transcribe_status_ready)
                return
            }

            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                Toast.makeText(context, context.getString(R.string.permission_required), Toast.LENGTH_SHORT).show()
                return
            }
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                tvStatus.text = context.getString(R.string.speech_not_available_status)
                return
            }

            stopActiveRecognition()
            stableText = etTranscript.text.toString().trim()
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer = recognizer
            isListening = true
            btnDictate.text = context.getString(R.string.transcribe_btn_stop)
            tvStatus.text = context.getString(R.string.transcribe_status_listening)

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    tvStatus.text = context.getString(R.string.transcribe_status_listening)
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    tvStatus.text = context.getString(R.string.processing)
                }
                override fun onError(error: Int) {
                    val msg = SpeechHelper.getErrorMessage(error)
                    tvStatus.text = msg
                    stopActiveRecognition()
                }
                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!spoken.isNullOrBlank()) {
                        val merged = if (stableText.isEmpty()) spoken else "$stableText $spoken"
                        etTranscript.setText(merged)
                        etTranscript.setSelection(merged.length)
                        tvStatus.text = context.getString(R.string.speech_converted)
                    }
                    stopActiveRecognition()
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!partial.isNullOrBlank()) {
                        val merged = if (stableText.isEmpty()) partial else "$stableText $partial"
                        etTranscript.setText(merged)
                        etTranscript.setSelection(merged.length)
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            recognizer.startListening(SpeechHelper.createSpeechRecognizerIntent(language))
        }

        fun startAudioFileTranscription() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                tvStatus.text = context.getString(R.string.transcribe_status_fallback_older_api)
                return
            }
            if (audioFilePath.isNullOrEmpty() || !File(audioFilePath).exists()) {
                tvStatus.text = context.getString(R.string.no_recording_to_save)
                return
            }
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                tvStatus.text = context.getString(R.string.speech_not_available_status)
                return
            }

            stopActiveRecognition()
            btnAutoTranscribe.isEnabled = false
            tvStatus.text = context.getString(R.string.transcribe_status_decoding)

            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(audioFilePath)
                var audioTrackIndex = -1
                var format: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val f = extractor.getTrackFormat(i)
                    val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) {
                        audioTrackIndex = i
                        format = f
                        break
                    }
                }
                if (audioTrackIndex == -1 || format == null) {
                    extractor.release()
                    tvStatus.text = context.getString(R.string.transcribe_status_fallback_error, "No audio track")
                    btnAutoTranscribe.isEnabled = true
                    return
                }

                val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val pipe = ParcelFileDescriptor.createPipe()
                activePipeRead = pipe[0]
                activePipeWrite = pipe[1]

                stableText = etTranscript.text.toString().trim()
                val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
                speechRecognizer = recognizer
                isListening = true

                val intent = SpeechHelper.createSpeechRecognizerIntent(language).apply {
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, channelCount)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, sampleRate)
                }

                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        val msg = SpeechHelper.getErrorMessage(error)
                        tvStatus.text = context.getString(R.string.transcribe_status_fallback_error, msg)
                        stopActiveRecognition()
                    }
                    override fun onResults(results: Bundle?) {
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        if (!spoken.isNullOrBlank()) {
                            val merged = if (stableText.isEmpty()) spoken else "$stableText $spoken"
                            etTranscript.setText(merged)
                            etTranscript.setSelection(merged.length)
                            tvStatus.text = context.getString(R.string.speech_converted)
                        } else {
                            tvStatus.text = context.getString(
                                R.string.transcribe_status_fallback_error,
                                "No speech detected"
                            )
                        }
                        stopActiveRecognition()
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        if (!partial.isNullOrBlank()) {
                            val merged = if (stableText.isEmpty()) partial else "$stableText $partial"
                            etTranscript.setText(merged)
                            etTranscript.setSelection(merged.length)
                        }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })

                recognizer.startListening(intent)

                // Decode compressed .m4a into raw PCM 16-bit into the write end of the pipe
                val writeFd = pipe[1]
                val trackFormat = format
                thread(name = "AudioPcmDecoder") {
                    var codec: MediaCodec? = null
                    try {
                        extractor.selectTrack(audioTrackIndex)
                        val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
                        codec = MediaCodec.createDecoderByType(mime)
                        codec.configure(trackFormat, null, null, 0)
                        codec.start()

                        val outStream = ParcelFileDescriptor.AutoCloseOutputStream(writeFd)
                        val bufferInfo = MediaCodec.BufferInfo()
                        var sawInputEos = false
                        var sawOutputEos = false

                        outStream.use { os ->
                            while (!sawOutputEos && isListening) {
                                if (!sawInputEos) {
                                    val inIdx = codec.dequeueInputBuffer(10_000)
                                    if (inIdx >= 0) {
                                        val inputBuf = codec.getInputBuffer(inIdx)
                                        if (inputBuf != null) {
                                            val sampleSize = extractor.readSampleData(inputBuf, 0)
                                            if (sampleSize < 0) {
                                                codec.queueInputBuffer(
                                                    inIdx, 0, 0, 0L,
                                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                                )
                                                sawInputEos = true
                                            } else {
                                                codec.queueInputBuffer(
                                                    inIdx, 0, sampleSize,
                                                    extractor.sampleTime, 0
                                                )
                                                extractor.advance()
                                            }
                                        }
                                    }
                                }

                                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                                if (outIdx >= 0) {
                                    val outBuf = codec.getOutputBuffer(outIdx)
                                    if (outBuf != null && bufferInfo.size > 0) {
                                        val chunk = ByteArray(bufferInfo.size)
                                        outBuf.position(bufferInfo.offset)
                                        outBuf.get(chunk)
                                        os.write(chunk)
                                    }
                                    codec.releaseOutputBuffer(outIdx, false)
                                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                        sawOutputEos = true
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error decoding audio to PCM", e)
                        mainHandler.post {
                            tvStatus.text = context.getString(
                                R.string.transcribe_status_fallback_error,
                                e.localizedMessage ?: "Decoder error"
                            )
                            stopActiveRecognition()
                        }
                    } finally {
                        try { codec?.stop() } catch (_: Exception) {}
                        try { codec?.release() } catch (_: Exception) {}
                        try { extractor.release() } catch (_: Exception) {}
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start audio file transcription", e)
                try { extractor.release() } catch (_: Exception) {}
                tvStatus.text = context.getString(
                    R.string.transcribe_status_fallback_error,
                    e.localizedMessage ?: "Unsupported"
                )
                stopActiveRecognition()
            }
        }

        btnAutoTranscribe.setOnClickListener { startAudioFileTranscription() }
        btnDictate.setOnClickListener { startLiveDictation() }

        val dialog = AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.transcribe_dialog_title))
            .setView(container)
            .setPositiveButton(context.getString(R.string.transcribe_btn_save), null)
            .setNegativeButton(context.getString(R.string.action_cancel), null)
            .create()

        dialog.setOnDismissListener { stopActiveRecognition() }
        dialog.show()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val transcript = etTranscript.text.toString().trim()
            if (transcript.isEmpty()) {
                Toast.makeText(context, context.getString(R.string.transcribe_empty_error), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val timestamp = SimpleDateFormat("MMM dd, yyyy - HH:mm", Locale.getDefault()).format(Date())
            val title = if (sourceTitle.isNotBlank()) {
                "$sourceTitle (Transcript)"
            } else {
                TextAnalyzer.generateSmartTitle(transcript)
            }
            val newNote = Note(
                id = 0,
                title = title,
                content = transcript,
                timestamp = timestamp,
                noteType = Note.TYPE_TEXT,
                category = category
            )
            onTextNoteCreated(newNote)
            Toast.makeText(context, context.getString(R.string.transcribe_saved_success), Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
    }
}
