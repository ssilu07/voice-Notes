package com.royals.voicenotes

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.LinearLayoutManager
import com.royals.voicenotes.databinding.FragmentTasksBinding
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class TasksFragment : Fragment() {

    private var _binding: FragmentTasksBinding? = null
    private val binding get() = _binding!!

    private val taskViewModel: TaskViewModel by activityViewModels()
    private val noteViewModel: NoteViewModel by activityViewModels()
    private lateinit var adapter: TasksAdapter

    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private var currentLanguage = Constants.DEFAULT_VOICE_LANGUAGE
    private var voiceDialog: AlertDialog? = null
    private var tvVoiceStatus: TextView? = null
    private var etVoiceText: EditText? = null
    private var recognizedText = ""

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            startVoiceInput()
        } else {
            Toast.makeText(requireContext(), "Microphone permission required", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTasksBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        currentLanguage = requireContext()
            .getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(Constants.KEY_VOICE_LANGUAGE, Constants.DEFAULT_VOICE_LANGUAGE)
            ?: Constants.DEFAULT_VOICE_LANGUAGE

        setupRecyclerView()
        observeTasks()

        noteViewModel.languageChanged.observe(viewLifecycleOwner) { event ->
            event.getContentIfNotHandled()?.let { langCode ->
                currentLanguage = langCode
            }
        }

        taskViewModel.voiceTaskRequested.observe(viewLifecycleOwner) { event ->
            event.getContentIfNotHandled()?.let {
                checkPermissionAndStartVoice()
            }
        }

        binding.btnClearCompleted.setOnClickListener {
            taskViewModel.deleteCompletedTasks()
        }
    }

    private fun setupRecyclerView() {
        adapter = TasksAdapter(
            onCheckedChange = { task, isChecked ->
                taskViewModel.update(task.copy(isCompleted = isChecked))
            },
            onDelete = { task ->
                taskViewModel.delete(task)
            }
        )

        binding.rvTasks.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = this@TasksFragment.adapter
        }
    }

    private fun observeTasks() {
        taskViewModel.allTasks.observe(viewLifecycleOwner) { tasks ->
            adapter.submitList(tasks)
            val hasCompleted = tasks.any { it.isCompleted }
            binding.btnClearCompleted.visibility = if (hasCompleted) View.VISIBLE else View.GONE
            binding.layoutEmptyTasks.visibility = if (tasks.isEmpty()) View.VISIBLE else View.GONE
            binding.rvTasks.visibility = if (tasks.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun checkPermissionAndStartVoice() {
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED) {
            startVoiceInput()
        } else {
            requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startVoiceInput() {
        if (!SpeechRecognizer.isRecognitionAvailable(requireContext())) {
            Toast.makeText(requireContext(), "Speech recognition not available", Toast.LENGTH_SHORT).show()
            return
        }
        showVoiceDialog()
        setupAndStartSpeechRecognizer()
    }

    private fun showVoiceDialog() {
        val input = EditText(requireContext()).apply {
            hint = "Say or type task title"
            setPadding(48, 32, 48, 32)
        }
        etVoiceText = input

        voiceDialog = AlertDialog.Builder(requireContext())
            .setTitle("Add Task with Voice")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotBlank()) {
                    taskViewModel.insert(Task(title = text))
                }
            }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { stopListening() }
            .create()

        voiceDialog?.show()
    }

    private fun setupAndStartSpeechRecognizer() {
        stopListening()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(requireContext())
        val intent = SpeechHelper.createSpeechRecognizerIntent(currentLanguage)

        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                isListening = false
            }
            override fun onError(error: Int) {
                isListening = false
            }
            override fun onResults(results: Bundle?) {
                isListening = false
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!matches.isNullOrEmpty()) {
                    val text = matches[0].replaceFirstChar { it.uppercase() }
                    etVoiceText?.setText(text)
                    etVoiceText?.setSelection(text.length)
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!matches.isNullOrEmpty()) {
                    etVoiceText?.setText(matches[0])
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        speechRecognizer?.startListening(intent)
    }

    private fun stopListening() {
        isListening = false
        speechRecognizer?.stopListening()
        speechRecognizer?.destroy()
        speechRecognizer = null
    }

    override fun onDestroyView() {
        super.onDestroyView()
        stopListening()
        voiceDialog?.dismiss()
        voiceDialog = null
        _binding = null
    }
}
