package com.royals.voicenotes

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import com.google.android.material.snackbar.Snackbar
import com.royals.voicenotes.databinding.ActivityMainBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var navController: NavController

    private val noteViewModel: NoteViewModel by viewModels()
    private val taskViewModel: TaskViewModel by viewModels()

    // Voice command state
    private var speechRecognizer: SpeechRecognizer? = null
    private var voiceCommandDialog: AlertDialog? = null
    private var tvVcStatus: TextView? = null
    private var tvVcHeard: TextView? = null
    private var ivMicIcon: ImageView? = null
    private var micPulseAnimator: ObjectAnimator? = null
    private var currentVoiceLanguage = "en-US"

    private val voiceCommandPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) startVoiceCommandListening()
        else Toast.makeText(this, "Microphone permission required for voice commands", Toast.LENGTH_SHORT).show()
    }

    private var isAuthenticated = false

    private val restoreFilePicker = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { handleRestoreFile(it) }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* permission result handled silently; reminder will still fire on older API */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Apply saved dark mode preference before setContentView
        applySavedTheme()

        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupActionBar()
        observeViewModel()
        setupNavigation()
        requestNotificationPermissionIfNeeded()

        // Show biometric prompt if enabled
        if (BiometricHelper.isBiometricEnabled(this) && !isAuthenticated) {
            showBiometricAuth()
        }
    }

    override fun onResume() {
        super.onResume()
        // Re-authenticate when app returns from background (if enabled)
        if (BiometricHelper.isBiometricEnabled(this) && !isAuthenticated) {
            showBiometricAuth()
        }
    }

    private fun showBiometricAuth() {
        BiometricHelper.authenticate(
            activity = this,
            onSuccess = { isAuthenticated = true },
            onError = { errorMsg ->
                if (errorMsg.isNotEmpty()) {
                    Toast.makeText(this, getString(R.string.biometric_auth_failed, errorMsg), Toast.LENGTH_SHORT).show()
                }
                finish() // Close app if auth fails/cancelled
            }
        )
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun setupActionBar() {
        supportActionBar?.title = "Voice Notes"
        supportActionBar?.elevation = 4f
    }

    private fun setupNavigation() {
        val navHostFragment = supportFragmentManager
            .findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        navController = navHostFragment.navController

        binding.tabHome.setOnClickListener {
            if (navController.currentDestination?.id != R.id.nav_home) {
                navController.popBackStack(R.id.nav_home, false)
            }
            updateTabSelection(Tab.HOME)
        }

        binding.tabNotes.setOnClickListener {
            if (navController.currentDestination?.id != R.id.nav_saved_notes) {
                navController.navigate(R.id.nav_saved_notes)
            }
            updateTabSelection(Tab.NOTES)
        }

        binding.tabTasks.setOnClickListener {
            if (navController.currentDestination?.id != R.id.nav_tasks) {
                navController.navigate(R.id.nav_tasks)
            }
            updateTabSelection(Tab.TASKS)
        }

        navController.addOnDestinationChangedListener { _, destination, _ ->
            when (destination.id) {
                R.id.nav_home -> updateTabSelection(Tab.HOME)
                R.id.nav_saved_notes -> updateTabSelection(Tab.NOTES)
                R.id.nav_tasks -> updateTabSelection(Tab.TASKS)
            }
        }

        binding.fab.setOnClickListener {
            if (navController.currentDestination?.id == R.id.nav_tasks) {
                taskViewModel.requestVoiceTask()
            } else {
                navController.navigate(R.id.nav_record)
            }
        }

        updateTabSelection(Tab.HOME)
    }

    private enum class Tab { HOME, NOTES, TASKS }

    private fun updateTabSelection(active: Tab) {
        val activeColor = ContextCompat.getColor(this, R.color.primary_500)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_hint)

        fun applyTab(icon: android.widget.ImageView, label: android.widget.TextView, selected: Boolean) {
            icon.setColorFilter(if (selected) activeColor else inactiveColor)
            label.setTextColor(if (selected) activeColor else inactiveColor)
            label.setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }

        applyTab(binding.icHome, binding.tvHome, active == Tab.HOME)
        applyTab(binding.icNotes, binding.tvNotes, active == Tab.NOTES)
        applyTab(binding.icTasks, binding.tvTasks, active == Tab.TASKS)
    }

    private fun observeViewModel() {
        noteViewModel.navigateToHome.observe(this) { event ->
            event.getContentIfNotHandled()?.let {
                navController.popBackStack(R.id.nav_home, false)
                updateTabSelection(Tab.HOME)
            }
        }
        noteViewModel.languageChanged.observe(this) { event ->
            event.getContentIfNotHandled()?.let { lang ->
                currentVoiceLanguage = lang
            }
        }
    }

    // --- Options Menu Logic ---

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        // Set biometric toggle state
        val biometricItem = menu.findItem(R.id.action_biometric_lock)
        biometricItem?.isChecked = BiometricHelper.isBiometricEnabled(this)
        // Hide biometric option if not available on device
        if (!BiometricHelper.isBiometricAvailable(this)) {
            biometricItem?.isVisible = false
        }
        // Set dark mode toggle state
        val darkModeItem = menu.findItem(R.id.action_dark_mode)
        darkModeItem?.isChecked = isDarkModeEnabled()
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_voice_command -> {
                checkVoicePermissionAndListen()
                true
            }
            R.id.action_delete_all -> {
                showDeleteAllConfirmation()
                true
            }
            R.id.action_about -> {
                showAboutDialog()
                true
            }
            R.id.action_language -> {
                showLanguageDialog()
                true
            }
            R.id.action_dark_mode -> {
                toggleDarkMode(item)
                true
            }
            R.id.action_biometric_lock -> {
                toggleBiometricLock(item)
                true
            }
            R.id.action_backup -> {
                backupNotes()
                true
            }
            R.id.action_restore -> {
                restoreNotes()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun toggleBiometricLock(item: MenuItem) {
        val newState = !item.isChecked
        if (newState) {
            // Verify biometric before enabling
            BiometricHelper.authenticate(
                activity = this,
                onSuccess = {
                    BiometricHelper.setBiometricEnabled(this, true)
                    item.isChecked = true
                    Toast.makeText(this, getString(R.string.biometric_enabled), Toast.LENGTH_SHORT).show()
                },
                onError = { errorMsg ->
                    if (errorMsg.isNotEmpty()) {
                        Toast.makeText(this, getString(R.string.biometric_auth_failed, errorMsg), Toast.LENGTH_SHORT).show()
                    }
                }
            )
        } else {
            BiometricHelper.setBiometricEnabled(this, false)
            item.isChecked = false
            Toast.makeText(this, getString(R.string.biometric_disabled), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showLanguageDialog() {
        val languages = arrayOf(
            "English (US)" to "en-US",
            "English (UK)" to "en-GB",
            "Spanish" to "es-ES",
            "French" to "fr-FR",
            "German" to "de-DE",
            "Italian" to "it-IT",
            "Portuguese" to "pt-PT",
            "Hindi" to "hi-IN",
            "Chinese" to "zh-CN",
            "Japanese" to "ja-JP"
        )
        val languageNames = languages.map { it.first }.toTypedArray()

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.select_language_title))
            .setItems(languageNames) { _, which ->
                val selectedLanguage = languages[which].second
                noteViewModel.onLanguageSelected(selectedLanguage)
                Toast.makeText(this, getString(R.string.language_set_to, languageNames[which]), Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showAboutDialog() {
        val aboutMessage = "${getString(R.string.about_version)}\n\n${getString(R.string.about_description)}\n\n${getString(R.string.about_developer)}"
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.about_title))
            .setMessage(aboutMessage)
            .setPositiveButton(getString(R.string.action_ok), null)
            .show()
    }

    // --- Voice Command System ---

    private fun checkVoicePermissionAndListen() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED) {
            startVoiceCommandListening()
        } else {
            voiceCommandPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startVoiceCommandListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Speech recognition not available on this device", Toast.LENGTH_SHORT).show()
            return
        }
        showVoiceCommandDialog()
        setupVoiceSpeechRecognizer()
    }

    private fun showVoiceCommandDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_voice_command, null)
        tvVcStatus = dialogView.findViewById(R.id.tv_vc_status)
        tvVcHeard = dialogView.findViewById(R.id.tv_vc_heard)
        ivMicIcon = dialogView.findViewById(R.id.iv_mic_icon)

        voiceCommandDialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setNegativeButton("Cancel") { _, _ -> stopVoiceCommand() }
            .setCancelable(true)
            .create()

        voiceCommandDialog?.setOnDismissListener { stopVoiceCommand() }
        voiceCommandDialog?.show()

        startMicPulse()
    }

    private fun startMicPulse() {
        micPulseAnimator = ObjectAnimator.ofFloat(ivMicIcon, View.ALPHA, 1f, 0.3f).apply {
            duration = 700
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }
    }

    private fun stopMicPulse() {
        micPulseAnimator?.cancel()
        ivMicIcon?.alpha = 1f
    }

    private fun setupVoiceSpeechRecognizer() {
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        val intent = SpeechHelper.createSpeechRecognizerIntent(currentVoiceLanguage)

        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                tvVcStatus?.text = "Listening..."
                tvVcHeard?.text = ""
            }
            override fun onBeginningOfSpeech() {
                tvVcStatus?.text = "I'm listening..."
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
                tvVcHeard?.text = "\"$partial\""
            }
            override fun onResults(results: Bundle?) {
                val heard = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
                tvVcHeard?.text = "\"$heard\""
                tvVcStatus?.text = "Got it!"
                stopMicPulse()
                voiceCommandDialog?.dismiss()
                executeVoiceCommand(heard)
            }
            override fun onError(error: Int) {
                stopMicPulse()
                val msg = SpeechHelper.getErrorMessage(error)
                tvVcStatus?.text = "Couldn't hear you. Try again."
                tvVcHeard?.text = msg
            }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { tvVcStatus?.text = "Processing..."; stopMicPulse() }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        speechRecognizer?.startListening(intent)
    }

    private fun executeVoiceCommand(heard: String) {
        when (val cmd = VoiceCommandProcessor.parse(heard)) {
            is VoiceCommandProcessor.Command.GoHome -> {
                navController.popBackStack(R.id.nav_home, false)
                updateTabSelection(Tab.HOME)
                showCommandFeedback("Going to Home")
            }
            is VoiceCommandProcessor.Command.GoNotes -> {
                navController.navigate(R.id.nav_saved_notes)
                updateTabSelection(Tab.NOTES)
                showCommandFeedback("Opening Notes")
            }
            is VoiceCommandProcessor.Command.GoTasks -> {
                navController.navigate(R.id.nav_tasks)
                updateTabSelection(Tab.TASKS)
                showCommandFeedback("Opening Tasks")
            }
            is VoiceCommandProcessor.Command.NewVoiceNote -> {
                navController.navigate(R.id.nav_record)
                showCommandFeedback("Starting new note")
            }
            is VoiceCommandProcessor.Command.NewAudioNote -> {
                navController.navigate(R.id.nav_audio_record)
                showCommandFeedback("Starting audio recording")
            }
            is VoiceCommandProcessor.Command.GoBack -> {
                navController.popBackStack()
                showCommandFeedback("Going back")
            }
            is VoiceCommandProcessor.Command.AddTask -> {
                val task = Task(title = cmd.text.replaceFirstChar { it.uppercase() })
                taskViewModel.insert(task)
                navController.navigate(R.id.nav_tasks)
                updateTabSelection(Tab.TASKS)
                showCommandFeedback("Task added: \"${cmd.text}\"")
            }
            is VoiceCommandProcessor.Command.Unknown -> {
                showCommandFeedback("Sorry, I didn't understand: \"${cmd.heard}\"")
            }
        }
    }

    private fun showCommandFeedback(message: String) {
        Snackbar.make(binding.root, message, Snackbar.LENGTH_SHORT).show()
    }

    private fun stopVoiceCommand() {
        stopMicPulse()
        speechRecognizer?.stopListening()
        speechRecognizer?.destroy()
        speechRecognizer = null
    }

    override fun onDestroy() {
        super.onDestroy()
        stopVoiceCommand()
    }

    // ---

    private fun showDeleteAllConfirmation() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.delete_all_title))
            .setMessage(getString(R.string.delete_all_confirmation))
            .setPositiveButton(getString(R.string.action_delete_all_confirm)) { _, _ ->
                // Cancel any scheduled reminder alarms before wiping all notes
                noteViewModel.allNotes.value?.forEach { note ->
                    if (note.hasReminder()) ReminderHelper.cancelReminder(this, note.id)
                }
                noteViewModel.deleteAll()
            }
            .setNegativeButton(getString(R.string.action_cancel), null)
            .show()
    }

    // --- Backup & Restore ---

    private fun backupNotes() {
        val notes = noteViewModel.allNotes.value
        if (notes.isNullOrEmpty()) {
            Toast.makeText(this, getString(R.string.no_notes_to_export), Toast.LENGTH_SHORT).show()
            return
        }
        val success = BackupHelper.exportBackup(this, notes)
        if (success) {
            Toast.makeText(this, getString(R.string.backup_success), Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, getString(R.string.backup_failed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun restoreNotes() {
        restoreFilePicker.launch("application/json")
    }

    private fun handleRestoreFile(uri: Uri) {
        val inputStream = contentResolver.openInputStream(uri)
        if (inputStream == null) {
            Toast.makeText(this, getString(R.string.restore_failed), Toast.LENGTH_SHORT).show()
            return
        }

        val notes = BackupHelper.parseBackup(inputStream)
        inputStream.close()

        if (notes == null) {
            Toast.makeText(this, getString(R.string.restore_failed), Toast.LENGTH_SHORT).show()
            return
        }

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.restore_confirm_title))
            .setMessage(getString(R.string.restore_confirm_message))
            .setPositiveButton(getString(R.string.action_restore)) { _, _ ->
                lifecycleScope.launch {
                    notes.forEach { note -> noteViewModel.insert(note) }
                    Toast.makeText(this@MainActivity, getString(R.string.restore_success, notes.size), Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(getString(R.string.action_cancel), null)
            .show()
    }

    // --- Permission Dialogs (HomeFragment se call ho sakte hain) ---

    fun showPermissionDeniedDialog() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.permission_dialog_title))
            .setMessage(getString(R.string.permission_dialog_message))
            .setPositiveButton(getString(R.string.action_settings_open)) { _, _ -> openAppSettings() }
            .setNegativeButton(getString(R.string.action_cancel), null)
            .show()
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        startActivity(intent)
    }

    // --- Dark Mode ---

    private fun applySavedTheme() {
        val mode = if (isDarkModeEnabled()) {
            AppCompatDelegate.MODE_NIGHT_YES
        } else {
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    private fun isDarkModeEnabled(): Boolean {
        val prefs = getSharedPreferences(Constants.PREFS_NAME, MODE_PRIVATE)
        return prefs.getBoolean(KEY_DARK_MODE, false)
    }

    private fun toggleDarkMode(item: MenuItem) {
        val newState = !item.isChecked
        val prefs = getSharedPreferences(Constants.PREFS_NAME, MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_DARK_MODE, newState).apply()
        item.isChecked = newState

        val mode = if (newState) {
            AppCompatDelegate.MODE_NIGHT_YES
        } else {
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    companion object {
        private const val KEY_DARK_MODE = "dark_mode_enabled"
    }

    override fun onBackPressed() {
        val currentId = navController.currentDestination?.id
        if (currentId == R.id.nav_home ||
            currentId == R.id.nav_saved_notes ||
            currentId == R.id.nav_tasks) {
            super.onBackPressed()
        } else {
            navController.popBackStack(R.id.nav_home, false)
        }
    }
}
