package com.royals.voicenotes.fragments

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.royals.voicenotes.AudioRecordingService
import com.royals.voicenotes.AudioTranscribeHelper
import com.royals.voicenotes.Constants
import com.royals.voicenotes.Note
import com.royals.voicenotes.NoteViewModel
import com.royals.voicenotes.R
import com.royals.voicenotes.RecordingState
import com.royals.voicenotes.databinding.FragmentAudioRecordBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@AndroidEntryPoint
class AudioRecordFragment : Fragment() {

    private val TAG = "AudioRecordFragment"

    private var _binding: FragmentAudioRecordBinding? = null
    private val binding get() = _binding!!

    private val noteViewModel: NoteViewModel by activityViewModels()

    private var recordingService: AudioRecordingService? = null
    private var isServiceBound = false
    private var serviceStateJob: Job? = null
    private var pendingStartAfterBind = false

    private var mediaPlayer: MediaPlayer? = null
    private var audioFilePath: String? = null
    private var selectedCategory: String = Note.CATEGORY_GENERAL

    private var isRecording = false
    private var isPaused = false
    private var isPlaying = false
    private var isTransitioning = false
    private var recordingDuration: Long = 0L
    private var isIndicatorAnimating = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? AudioRecordingService.LocalBinder ?: return
            recordingService = binder.getService()
            isServiceBound = true

            observeServiceState()

            val currentState = recordingService?.recordingState?.value
            if (currentState != null && currentState.isRecording) {
                // Re-attach cleanly to an ongoing background recording
                audioFilePath = currentState.audioFilePath
                applyRecordingUiState(currentState)
                pendingStartAfterBind = false
            } else if (pendingStartAfterBind) {
                pendingStartAfterBind = false
                startRecordingViaService()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isServiceBound = false
            recordingService = null
            serviceStateJob?.cancel()
            serviceStateJob = null
        }
    }

    // Permission launcher
    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            Log.i(TAG, "Audio permission granted")
            bindAndStartRecording()
        } else {
            Log.e(TAG, "Audio permission denied")
            Toast.makeText(requireContext(), getString(R.string.recording_permission_required), Toast.LENGTH_LONG).show()
            findNavController().navigateUp()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAudioRecordBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        savedInstanceState?.let { state ->
            selectedCategory = state.getString(KEY_CATEGORY, Note.CATEGORY_GENERAL)
        }

        setupCategoryChips()
        selectCategoryChip(selectedCategory)
        setupClickListeners()
        checkPermissionAndStartRecording()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_CATEGORY, selectedCategory)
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

    private fun setupClickListeners() {
        binding.btnPauseResumeRecording.setOnClickListener {
            if (isTransitioning) return@setOnClickListener
            if (isPaused) resumeRecording() else pauseRecording()
        }

        binding.btnStopRecording.setOnClickListener {
            if (isRecording && !isTransitioning) {
                stopRecording()
            }
        }

        binding.btnPlayPause.setOnClickListener {
            if (isTransitioning) return@setOnClickListener
            if (isPlaying) {
                pausePlayback()
            } else {
                startPlayback()
            }
        }

        binding.btnTranscribeRecording.setOnClickListener {
            if (isPlaying) pausePlayback()
            val timeOnly = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            AudioTranscribeHelper.showTranscribeDialog(
                context = requireContext(),
                audioFilePath = audioFilePath,
                sourceTitle = "Voice Recording $timeOnly",
                category = selectedCategory,
                onTextNoteCreated = { textNote ->
                    noteViewModel.insert(textNote)
                }
            )
        }

        binding.btnSaveRecording.setOnClickListener {
            if (!isTransitioning) saveRecording()
        }

        binding.btnDiscardRecording.setOnClickListener {
            if (!isTransitioning) showDiscardConfirmation()
        }

        binding.btnClose.setOnClickListener {
            if (isRecording) {
                Toast.makeText(requireContext(), getString(R.string.stop_recording_first), Toast.LENGTH_SHORT).show()
            } else {
                findNavController().navigateUp()
            }
        }
    }

    private fun checkPermissionAndStartRecording() {
        when {
            ContextCompat.checkSelfPermission(
                requireContext(), Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED -> {
                bindAndStartRecording()
            }
            else -> {
                requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    private fun bindAndStartRecording() {
        pendingStartAfterBind = true
        val intent = Intent(requireContext(), AudioRecordingService::class.java)
        requireContext().bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun observeServiceState() {
        serviceStateJob?.cancel()
        val service = recordingService ?: return
        serviceStateJob = viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                service.recordingState.collect { state ->
                    if (_binding == null) return@collect
                    applyRecordingUiState(state)
                }
            }
        }
    }

    private fun applyRecordingUiState(state: RecordingState) {
        isRecording = state.isRecording
        isPaused = state.isPaused
        if (state.audioFilePath != null) {
            audioFilePath = state.audioFilePath
        }

        if (state.isRecording) {
            updateTimerDisplay(state.elapsedMillis)
            if (!state.isPaused) {
                binding.waveformVisualizer.addAmplitude(state.maxAmplitude)
                binding.tvStatus.text = "🔴 Recording..."
                binding.btnPauseResumeRecording.setImageResource(R.drawable.ic_pause)
                binding.btnPauseResumeRecording.backgroundTintList =
                    ContextCompat.getColorStateList(requireContext(), R.color.primary_500)
                if (!isIndicatorAnimating) {
                    isIndicatorAnimating = true
                    animateRecordingIndicator()
                }
            } else {
                binding.tvStatus.text = "⏸️ Recording paused"
                binding.btnPauseResumeRecording.setImageResource(R.drawable.ic_mic)
                binding.btnPauseResumeRecording.backgroundTintList =
                    ContextCompat.getColorStateList(requireContext(), R.color.green_600)
            }
            binding.btnStopRecording.isEnabled = true
            binding.btnPauseResumeRecording.isEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
            binding.btnPlayPause.isEnabled = false
            binding.btnSaveRecording.isEnabled = false
            binding.recordingIndicator.visibility = View.VISIBLE
            binding.playbackControls.visibility = View.GONE
        }
    }

    private fun startRecordingViaService() {
        val service = recordingService ?: return
        if (isRecording || isTransitioning) return
        isTransitioning = true
        try {
            val intent = Intent(requireContext(), AudioRecordingService::class.java)
            ContextCompat.startForegroundService(requireContext(), intent)

            binding.waveformVisualizer.clear()
            val path = service.startRecording()
            if (path != null) {
                audioFilePath = path
                isRecording = true
                isPaused = false
                Toast.makeText(requireContext(), getString(R.string.recording_started), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(requireContext(), getString(R.string.recording_start_failed), Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording via service", e)
            Toast.makeText(requireContext(), getString(R.string.recording_start_failed), Toast.LENGTH_SHORT).show()
        } finally {
            isTransitioning = false
        }
    }

    private fun pauseRecording() {
        if (!isRecording || isPaused || isTransitioning) return
        isTransitioning = true
        try {
            recordingService?.pauseRecording()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pause recording", e)
        } finally {
            isTransitioning = false
        }
    }

    private fun resumeRecording() {
        if (!isRecording || !isPaused || isTransitioning) return
        isTransitioning = true
        try {
            recordingService?.resumeRecording()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to resume recording", e)
        } finally {
            isTransitioning = false
        }
    }

    private fun stopRecording() {
        if (!isRecording || isTransitioning) return
        isTransitioning = true
        try {
            val result = recordingService?.stopRecording()
            if (result != null) {
                audioFilePath = result.first ?: audioFilePath
                recordingDuration = result.second
            }
            isRecording = false
            isPaused = false
            isIndicatorAnimating = false

            updateTimerDisplay(recordingDuration)
            binding.tvStatus.text = "✅ Recording completed"
            binding.btnStopRecording.isEnabled = false
            binding.btnPauseResumeRecording.isEnabled = false
            binding.btnPlayPause.isEnabled = true
            binding.btnSaveRecording.isEnabled = true
            binding.recordingIndicator.visibility = View.GONE
            binding.playbackControls.visibility = View.VISIBLE
            binding.btnPlayPause.setImageResource(R.drawable.ic_play)

            Log.i(TAG, "Recording stopped. Duration: ${recordingDuration}ms")
            Toast.makeText(requireContext(), getString(R.string.recording_stopped), Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop recording", e)
            Toast.makeText(requireContext(), getString(R.string.recording_stop_error), Toast.LENGTH_SHORT).show()
        } finally {
            isTransitioning = false
        }
    }

    private fun startPlayback() {
        try {
            if (audioFilePath != null && File(audioFilePath!!).exists()) {
                releaseMediaPlayer()
                mediaPlayer = MediaPlayer().apply {
                    setDataSource(audioFilePath)
                    prepare()
                    start()
                }

                isPlaying = true
                binding.btnPlayPause.setImageResource(R.drawable.ic_pause)
                binding.tvStatus.text = "▶️ Playing recording..."

                mediaPlayer?.setOnCompletionListener {
                    isPlaying = false
                    if (_binding != null) {
                        binding.btnPlayPause.setImageResource(R.drawable.ic_play)
                        binding.tvStatus.text = "✅ Recording completed"
                    }
                }

                Log.i(TAG, "Playback started")
            }
        } catch (e: IOException) {
            Log.e(TAG, "Failed to start playback", e)
            Toast.makeText(requireContext(), getString(R.string.playback_failed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun pausePlayback() {
        try {
            if (isPlaying) {
                mediaPlayer?.pause()
                isPlaying = false
                binding.btnPlayPause.setImageResource(R.drawable.ic_play)
                binding.tvStatus.text = "⏸️ Playback paused"
                Log.i(TAG, "Playback paused")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pause playback", e)
        }
    }

    private fun saveRecording() {
        if (audioFilePath != null && File(audioFilePath!!).exists()) {
            val timestamp = SimpleDateFormat("MMM dd, yyyy - HH:mm", Locale.getDefault()).format(Date())
            val timeOnly = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            val title = "Voice Recording $timeOnly"
            val fileName = File(audioFilePath!!).name
            val durationFormatted = formatDuration(recordingDuration)

            val content = "🎤 Audio recording\n📁 File: $fileName\n⏱️ Duration: $durationFormatted"

            val note = Note(
                id = 0,
                title = title,
                content = content,
                timestamp = timestamp,
                noteType = Note.TYPE_AUDIO,
                audioFilePath = audioFilePath,
                category = selectedCategory
            )

            noteViewModel.insert(note)
            Toast.makeText(requireContext(), getString(R.string.recording_saved_success), Toast.LENGTH_SHORT).show()
            findNavController().navigateUp()
        } else {
            Toast.makeText(requireContext(), getString(R.string.no_recording_to_save), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showDiscardConfirmation() {
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.discard_recording_title))
            .setMessage(getString(R.string.discard_recording_message))
            .setPositiveButton(getString(R.string.action_discard)) { _, _ ->
                discardRecording()
            }
            .setNegativeButton(getString(R.string.action_cancel), null)
            .show()
    }

    private fun discardRecording() {
        releaseMediaPlayer()
        binding.waveformVisualizer.clear()
        val deleted = recordingService?.discardRecording() ?: run {
            val path = audioFilePath
            if (path != null) {
                val file = File(path)
                !file.exists() || file.delete()
            } else {
                true
            }
        }
        if (!deleted) {
            Log.e(TAG, "Failed to delete recording: $audioFilePath")
            Toast.makeText(requireContext(), getString(R.string.recording_delete_failed), Toast.LENGTH_SHORT).show()
            return
        }
        isRecording = false
        isPaused = false
        Toast.makeText(requireContext(), getString(R.string.recording_discarded), Toast.LENGTH_SHORT).show()
        findNavController().navigateUp()
    }

    private fun updateTimerDisplay(millis: Long) {
        val seconds = (millis / 1000) % 60
        val minutes = (millis / (1000 * 60)) % 60
        val hours = millis / (1000 * 60 * 60)

        val timeString = if (hours > 0) {
            String.format(Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
        }

        binding.tvTimer.text = timeString
    }

    private fun formatDuration(millis: Long): String {
        val seconds = (millis / 1000) % 60
        val minutes = (millis / (1000 * 60)) % 60
        return String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
    }

    private fun animateRecordingIndicator() {
        if (_binding == null || !isRecording) {
            isIndicatorAnimating = false
            return
        }
        binding.recordingIndicator.animate()
            .alpha(0.3f)
            .setDuration(Constants.RECORDING_ANIMATION_DURATION_MS)
            .withEndAction {
                if (isRecording && _binding != null) {
                    binding.recordingIndicator.animate()
                        .alpha(1f)
                        .setDuration(Constants.RECORDING_ANIMATION_DURATION_MS)
                        .withEndAction {
                            if (isRecording && _binding != null) {
                                animateRecordingIndicator()
                            } else {
                                isIndicatorAnimating = false
                            }
                        }
                        .start()
                } else {
                    isIndicatorAnimating = false
                }
            }
            .start()
    }

    private fun releaseMediaPlayer() {
        try {
            mediaPlayer?.apply {
                try {
                    if (isPlaying) stop()
                } catch (e: Exception) {
                    Log.e(TAG, "Error stopping player", e)
                } finally {
                    release()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing player", e)
        }
        mediaPlayer = null
        isPlaying = false
    }

    override fun onPause() {
        super.onPause()
        // Only pause local preview playback; foreground service keeps recording alive in background!
        if (isPlaying) {
            pausePlayback()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        isIndicatorAnimating = false
        serviceStateJob?.cancel()
        serviceStateJob = null
        if (isServiceBound) {
            try {
                requireContext().unbindService(serviceConnection)
            } catch (_: Exception) {}
            isServiceBound = false
        }
        recordingService = null
        if (_binding != null) {
            binding.waveformVisualizer.clear()
        }
        releaseMediaPlayer()
        _binding = null
    }

    companion object {
        private const val KEY_CATEGORY = "key_audio_category"
    }
}
