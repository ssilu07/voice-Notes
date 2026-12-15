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
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.os.bundleOf
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import com.google.android.material.snackbar.Snackbar
import com.royals.voicenotes.databinding.ActivityMainBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    private var currentVoiceLanguage = Constants.DEFAULT_VOICE_LANGUAGE

    private val voiceCommandPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) startVoiceCommandListening()
        else Toast.makeText(this, "Microphone permission required for voice commands", Toast.LENGTH_SHORT).show()
    }

    private var isAuthenticated = false
    private var isAuthenticating = false
    private var suppressNextLock = false
    private var pendingDeepLinkNoteId: Int = -1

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
        currentVoiceLanguage = getSharedPreferences(Constants.PREFS_NAME, MODE_PRIVATE)
            .getString(Constants.KEY_VOICE_LANGUAGE, Constants.DEFAULT_VOICE_LANGUAGE)
            ?: Constants.DEFAULT_VOICE_LANGUAGE

        super.onCreate(savedInstanceState)
        savedInstanceState?.let { state ->
            isAuthenticated = state.getBoolean(KEY_IS_AUTHENTICATED, false)
            currentVoiceLanguage = state.getString(KEY_VOICE_LANGUAGE, "en-US")
            pendingDeepLinkNoteId = state.getInt(KEY_PENDING_DEEP_LINK_NOTE_ID, -1)
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupActionBar()
        observeViewModel()
        setupNavigation()
        requestNotificationPermissionIfNeeded()
        if (savedInstanceState == null) {
            handleQuickRecordIntent(intent)
            handleDeepLinkIntent(intent)
        }

        // Show biometric prompt if enabled
        if (BiometricHelper.isBiometricEnabled(this) && !isAuthenticated) {
            showBiometricAuth()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_IS_AUTHENTICATED, isAuthenticated)
        outState.putString(KEY_VOICE_LANGUAGE, currentVoiceLanguage)
        outState.putInt(KEY_PENDING_DEEP_LINK_NOTE_ID, pendingDeepLinkNoteId)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleQuickRecordIntent(intent)
        handleDeepLinkIntent(intent)
    }

    private fun handleDeepLinkIntent(intent: Intent?) {
        val noteId = intent?.getIntExtra("noteId", -1) ?: -1
        if (noteId == -1) return
        intent?.removeExtra("noteId")

        if (BiometricHelper.isBiometricEnabled(this) && !isAuthenticated) {
            pendingDeepLinkNoteId = noteId
        } else {
            openNoteById(noteId)
        }
    }

    private fun openNoteById(noteId: Int) {
        lifecycleScope.launch {
            val note = noteViewModel.getNoteById(noteId) ?: return@launch
            when {
                note.isTextNote() -> {
                    binding.root.post {
                        if (::navController.isInitialized) {
                            navController.navigate(R.id.nav_view_note, bundleOf("noteId" to note.id))
                        }
                    }
                }
                note.isAudioNote() -> {
                    AudioPlayerDialog(
                        context = this@MainActivity,
                        note = note,
                        onDeleteClick = {
                            noteViewModel.delete(note)
                            Toast.makeText(
                                this@MainActivity,
                                getString(R.string.audio_recording_deleted),
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onCreateTextNote = { textNote ->
                            noteViewModel.insert(textNote)
                        }
                    ).show()
                }
            }
        }
    }

    private fun handleQuickRecordIntent(intent: Intent?) {
        if (intent?.action == ACTION_QUICK_RECORD) {
            binding.root.post {
                if (::navController.isInitialized && navController.currentDestination?.id != R.id.nav_audio_record) {
                    navController.navigate(R.id.nav_audio_record)
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !suppressNextLock) {
            isAuthenticated = false
        }
    }

    override fun onResume() {
        super.onResume()
        suppressNextLock = false
        // Re-authenticate when app returns from background (if enabled)
        if (BiometricHelper.isBiometricEnabled(this) && !isAuthenticated && !isAuthenticating) {
            showBiometricAuth()
        }
    }

    private fun showBiometricAuth() {
        if (isAuthenticating) return
        isAuthenticating = true
        BiometricHelper.authenticate(
            activity = this,
            onSuccess = {
                isAuthenticating = false
                isAuthenticated = true
                if (pendingDeepLinkNoteId != -1) {
                    val noteId = pendingDeepLinkNoteId
                    pendingDeepLinkNoteId = -1
                    openNoteById(noteId)
                }
            },
            onError = { errorMsg ->
                isAuthenticating = false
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
        setSupportActionBar(binding.toolbar)
        supportActionBar?.title = "Voice Notes"
        binding.toolbar.overflowIcon?.let { icon ->
            DrawableCompat.setTint(icon.mutate(), ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        return navController.navigateUp() || super.onSupportNavigateUp()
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
            syncTabWithDestination(destination.id)
            updateChromeForDestination(destination.id)
        }

        binding.fab.setOnClickListener {
            if (navController.currentDestination?.id == R.id.nav_tasks) {
                taskViewModel.requestVoiceTask()
            } else {
                navController.navigate(R.id.nav_record)
            }
        }

        syncTabWithDestination(navController.currentDestination?.id)
        updateChromeForDestination(navController.currentDestination?.id)
    }

    private fun updateChromeForDestination(destinationId: Int?) {
        val title = when (destinationId) {
            R.id.nav_home, null -> "Voice Notes"
            R.id.nav_saved_notes -> "My Notes"
            R.id.nav_tasks -> "Tasks"
            R.id.nav_record -> "Voice to Text"
            R.id.nav_audio_record -> "Audio Recording"
            R.id.nav_view_note -> "View Note"
            else -> "Voice Notes"
        }
        supportActionBar?.title = title

        val isTopLevel = destinationId == R.id.nav_home ||
            destinationId == R.id.nav_saved_notes ||
            destinationId == R.id.nav_tasks ||
            destinationId == null

        // Show up arrow only on secondary screens without their own back button (nav_record)
        supportActionBar?.setDisplayHomeAsUpEnabled(destinationId == R.id.nav_record)

        // Hide bottom bar and FAB on secondary screens so they get full height
        binding.bottomNavContainer.visibility = if (isTopLevel) View.VISIBLE else View.GONE
        if (isTopLevel) binding.fab.show() else binding.fab.hide()

        val params = binding.navHostFragment.layoutParams as? androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams
        if (params != null) {
            val bottomPx = if (isTopLevel) (64 * resources.displayMetrics.density).toInt() else 0
            if (params.bottomMargin != bottomPx) {
                params.bottomMargin = bottomPx
                binding.navHostFragment.layoutParams = params
            }
        }
    }

    private fun syncTabWithDestination(destinationId: Int?) {
        when (destinationId) {
            R.id.nav_saved_notes -> updateTabSelection(Tab.NOTES)
            R.id.nav_tasks -> updateTabSelection(Tab.TASKS)
            R.id.nav_home, null -> updateTabSelection(Tab.HOME)
        }
    }

    private enum class Tab { HOME, NOTES, TASKS }

    private fun updateTabSelection(active: Tab) {
        val activeColor = ContextCompat.getColor(this, R.color.primary_accent)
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
        // Ensure crisp tint on Voice Command mic icon in both Light and Dark mode
        menu.findItem(R.id.action_voice_command)?.icon?.let { icon ->
            DrawableCompat.setTint(icon.mutate(), ContextCompat.getColor(this, R.color.primary_accent))
        }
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
        val checkedIndex = languages.indexOfFirst { it.second == currentVoiceLanguage }.coerceAtLeast(0)

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.select_language_title))
            .setSingleChoiceItems(languageNames, checkedIndex) { dialog, which ->
                val selectedLanguage = languages[which].second
                currentVoiceLanguage = selectedLanguage
                getSharedPreferences(Constants.PREFS_NAME, MODE_PRIVATE)
                    .edit()
                    .putString(Constants.KEY_VOICE_LANGUAGE, selectedLanguage)
                    .apply()
                noteViewModel.onLanguageSelected(selectedLanguage)
                Toast.makeText(this, getString(R.string.language_set_to, languageNames[which]), Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton(getString(R.string.action_cancel), null)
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
        micPulseAnimator = null
        tvVcStatus = null
        tvVcHeard = null
        ivMicIcon = null
        speechRecognizer?.stopListening()
        speechRecognizer?.destroy()
        speechRecognizer = null
    }

    override fun onDestroy() {
        voiceCommandDialog?.setOnDismissListener(null)
        voiceCommandDialog?.dismiss()
        voiceCommandDialog = null
        stopVoiceCommand()
        super.onDestroy()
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
        lifecycleScope.launch {
            val notes = noteViewModel.getAllNotesIncludingArchived()
            val tasks = taskViewModel.getAllTasksList()
            if (notes.isEmpty() && tasks.isEmpty()) {
                Toast.makeText(this@MainActivity, getString(R.string.no_notes_to_export), Toast.LENGTH_SHORT).show()
                return@launch
            }
            val success = withContext(Dispatchers.IO) {
                BackupHelper.exportBackup(this@MainActivity, notes, tasks)
            }
            if (success) {
                Toast.makeText(this@MainActivity, getString(R.string.backup_success), Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this@MainActivity, getString(R.string.backup_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun restoreNotes() {
        suppressNextLock = true
        restoreFilePicker.launch("*/*")
    }

    private fun handleRestoreFile(uri: Uri) {
        lifecycleScope.launch {
            val backupData = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openInputStream(uri)?.use { inputStream ->
                        BackupHelper.restoreBackup(this@MainActivity, inputStream)
                    }
                } catch (_: Exception) {
                    null
                }
            }

            if (backupData == null) {
                Toast.makeText(this@MainActivity, getString(R.string.restore_failed), Toast.LENGTH_SHORT).show()
                return@launch
            }

            androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                .setTitle(getString(R.string.restore_confirm_title))
                .setMessage(
                    getString(
                        R.string.restore_confirm_message_full,
                        backupData.notes.size,
                        backupData.tasks.size
                    )
                )
                .setPositiveButton(getString(R.string.action_restore)) { _, _ ->
                    lifecycleScope.launch {
                        val now = System.currentTimeMillis()
                        backupData.notes.forEach { note ->
                            val insertedId = noteViewModel.insertAndReturnId(note)
                            val reminderTime = note.reminderTime
                            if (reminderTime != null && reminderTime > now) {
                                ReminderHelper.scheduleReminder(
                                    this@MainActivity,
                                    note.copy(id = insertedId.toInt()),
                                    reminderTime
                                )
                            }
                        }
                        backupData.tasks.forEach { task ->
                            taskViewModel.insertDirect(task)
                        }
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.restore_success_full, backupData.notes.size, backupData.tasks.size),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                .setNegativeButton(getString(R.string.action_cancel), null)
                .show()
        }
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
        const val ACTION_QUICK_RECORD = "com.royals.voicenotes.ACTION_QUICK_RECORD"
        private const val KEY_DARK_MODE = "dark_mode_enabled"
        private const val KEY_IS_AUTHENTICATED = "key_is_authenticated"
        private const val KEY_VOICE_LANGUAGE = "key_voice_language"
        private const val KEY_PENDING_DEEP_LINK_NOTE_ID = "key_pending_deep_link_note_id"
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
