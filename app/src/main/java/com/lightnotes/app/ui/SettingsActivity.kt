package com.lightnotes.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.lightnotes.app.BuildConfig
import com.lightnotes.app.data.PreferencesRepository
import com.lightnotes.app.databinding.ActivitySettingsBinding
import com.lightnotes.app.security.BiometricHelper
import com.lightnotes.app.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val viewModel: SettingsViewModel by viewModels()
    private val prefsRepo by lazy { PreferencesRepository.getInstance(this) }

    private var pendingPassphrase: String = ""

    private val exportJsonLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) exportJsonToUri(uri)
    }

    private val importJsonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) importJsonFromUri(uri)
    }

    private val exportEncryptedLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        if (uri != null) exportEncryptedToUri(uri, pendingPassphrase)
    }

    private val importEncryptedLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) importEncryptedFromUri(uri, pendingPassphrase)
    }

    // SOLCards – Google Keep ZIP archives
    private val keepPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        viewModel.importKeep(it)
    }
    private val importHeyTapLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) importHeyTapFromUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        HighRefreshRateHelper.applyHighRefreshRate(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        pendingPassphrase = savedInstanceState?.getString(STATE_PENDING_PASSPHRASE).orEmpty()

        setupWindowInsets()
        setupToolbar()
        setupThemeSettings()
        setupBiometricSettings()
        setupBackupActions()
        setupAiSettings()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PENDING_PASSPHRASE, pendingPassphrase)
    }

    private fun setupWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.settingsRoot) { _, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.settingsToolbar.setPadding(0, systemBars.top, 0, 0)
            binding.settingsScrollView.setPadding(0, 0, 0, systemBars.bottom)
            insets
        }
    }

    private fun openExternalUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "No browser app found to open link", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupToolbar() {
        binding.settingsToolbar.setNavigationOnClickListener {
            finish()
        }
        binding.tvAppVersion.text = "SOLCards v${BuildConfig.VERSION_NAME}"

        binding.btnUserGuide.setOnClickListener {
            openExternalUrl("https://github.com/krylovolegv/SOLCards#readme")
        }
        binding.btnGithubRepo.setOnClickListener {
            openExternalUrl("https://github.com/krylovolegv/SOLCards")
        }
    }

    private fun setupThemeSettings() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                prefsRepo.themeModeFlow.collect { mode ->
                    binding.tvThemeSummary.text = when (mode) {
                        1 -> "Светлая"
                        2 -> "Тёмная OLED"
                        else -> "Как в системе"
                    }
                }
            }
        }

        binding.btnThemeMode.setOnClickListener {
            val options = arrayOf("Как в системе", "Светлая", "Тёмная OLED")
            lifecycleScope.launch {
                val currentMode = prefsRepo.themeModeFlow.first()
                AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Выберите тему")
                    .setSingleChoiceItems(options, currentMode) { dialog, which ->
                        lifecycleScope.launch {
                            prefsRepo.setThemeMode(which)
                            binding.tvThemeSummary.text = options[which]
                            UiFormatUtils.applyThemeMode(which)
                        }
                        dialog.dismiss()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        }
    }

    private fun setupBiometricSettings() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.biometricLockEnabled.collect { isEnabled ->
                    binding.switchBiometricLock.isChecked = isEnabled
                }
            }
        }

        binding.btnToggleBiometricLock.setOnClickListener {
            val willEnable = !binding.switchBiometricLock.isChecked
            if (willEnable) {
                if (BiometricHelper.canAuthenticate(this)) {
                    BiometricHelper.authenticate(
                        activity = this,
                        title = "Enable App Lock",
                        subtitle = "Authenticate to confirm biometric lock",
                        onSuccess = {
                            viewModel.setBiometricLockEnabled(true)
                            binding.switchBiometricLock.isChecked = true
                            Toast.makeText(this, "Biometric lock enabled", Toast.LENGTH_SHORT).show()
                        },
                        onError = {
                            Toast.makeText(this, "Authentication failed", Toast.LENGTH_SHORT).show()
                        }
                    )
                } else {
                    Toast.makeText(this, "Biometric authentication not available on this device", Toast.LENGTH_SHORT).show()
                }
            } else {
                // Critical security gate: authenticate BEFORE disabling
                if (BiometricHelper.canAuthenticate(this)) {
                    BiometricHelper.authenticate(
                        activity = this,
                        title = "Disable App Lock",
                        subtitle = "Authenticate to disable biometric lock",
                        onSuccess = {
                            viewModel.setBiometricLockEnabled(false)
                            binding.switchBiometricLock.isChecked = false
                            Toast.makeText(this, "Biometric lock disabled", Toast.LENGTH_SHORT).show()
                        },
                        onError = {
                            Toast.makeText(this, "Authentication required to disable lock", Toast.LENGTH_SHORT).show()
                        }
                    )
                } else {
                    Toast.makeText(this, "Cannot verify device credentials to disable lock", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun setupBackupActions() {
        val dateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

        binding.btnExportJson.setOnClickListener {
            exportJsonLauncher.launch("SOLCards_Backup_${dateFormat.format(Date())}.json")
        }

        binding.btnImportJson.setOnClickListener {
            importJsonLauncher.launch(arrayOf("application/json", "text/plain"))
        }

        binding.btnExportEncrypted.setOnClickListener {
            promptTextInputDialog(
                title = "Задайте пароль копии",
                hint = "Введите пароль",
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            ) { passphrase ->
                if (passphrase.isBlank()) {
                    Toast.makeText(this, "Требуется пароль", Toast.LENGTH_SHORT).show()
                } else {
                    pendingPassphrase = passphrase
                    exportEncryptedLauncher.launch("SOLCards_Backup_${dateFormat.format(Date())}.enotes")
                }
            }
        }

        binding.btnImportEncrypted.setOnClickListener {
            promptTextInputDialog(
                title = "Пароль резервной копии",
                hint = "Введите пароль",
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            ) { passphrase ->
                if (passphrase.isBlank()) {
                    Toast.makeText(this, "Требуется пароль", Toast.LENGTH_SHORT).show()
                } else {
                    pendingPassphrase = passphrase
                    importEncryptedLauncher.launch(arrayOf("*/*"))
                }
            }
        }

        binding.btnImportKeep.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Перенос из Google Keep")
                .setMessage("В Google Takeout выберите только Keep и формат ZIP. Скачайте экспорт на телефон и выберите сразу все его части без распаковки.\n\nЗаметки добавятся к вашим. Повторный импорт тех же записей пропустит их. Ярлыки сохранятся в тексте. Цвета будут подобраны из палитры SOLCards.\n\nДля временной копии ZIP и вложений нужно свободное место. Дождитесь отчёта на этом экране.")
                .setPositiveButton("Выбрать ZIP") { _, _ ->
                    keepPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                }
                .setNeutralButton("Google Takeout") { _, _ ->
                    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://takeout.google.com/"))) }
                    catch (_: ActivityNotFoundException) { Toast.makeText(this, "Откройте takeout.google.com", Toast.LENGTH_LONG).show() }
                }
                .setNegativeButton("Отмена", null).show()
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.keepProgress.collect { state ->
                    binding.btnImportKeep.isEnabled = state?.first != true
                    binding.tvImportKeep.text = if (state?.first == true) state.second else "Выбрать ZIP из Google Takeout"
                    if (state?.first == false) {
                        AlertDialog.Builder(this@SettingsActivity)
                            .setTitle("Импорт Google Keep").setMessage(state.second)
                            .setPositiveButton("Готово") { _, _ -> viewModel.acknowledgeKeep() }
                            .setOnCancelListener { viewModel.acknowledgeKeep() }.show()
                    }
                }
            }
        }

        binding.btnImportHeyTap.setOnClickListener {
            importHeyTapLauncher.launch(arrayOf("application/json", "text/plain"))
        }
    }

    private fun exportJsonToUri(uri: Uri) {
        lifecycleScope.launch {
            try {
                val jsonString = viewModel.exportBackupJson()
                withContext(Dispatchers.IO) {
                    val os = contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("Could not open destination file")
                    os.use { it.write(jsonString.toByteArray(Charsets.UTF_8)) }
                }
                Toast.makeText(this@SettingsActivity, "Копия сохранена", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@SettingsActivity, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun importJsonFromUri(uri: Uri) {
        lifecycleScope.launch {
            try {
                val jsonString = withContext(Dispatchers.IO) {
                    val stream = contentResolver.openInputStream(uri)
                        ?: throw IllegalArgumentException("Could not read file")
                    stream.use { it.bufferedReader(Charsets.UTF_8).readText() }
                }
                val count = viewModel.importBackupJson(jsonString)
                Toast.makeText(this@SettingsActivity, "Imported/merged $count notes", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@SettingsActivity, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun exportEncryptedToUri(uri: Uri, passphrase: String) {
        lifecycleScope.launch {
            try {
                if (passphrase.isBlank()) throw IllegalStateException("Missing passphrase; please retry")
                withContext(Dispatchers.IO) {
                    val os = contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("Could not open destination file")
                    os.use { viewModel.exportEncryptedBackup(passphrase, it) }
                }
                Toast.makeText(this@SettingsActivity, "Зашифрованная копия сохранена", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@SettingsActivity, "Encrypted export failed: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                pendingPassphrase = ""
            }
        }
    }

    private fun importEncryptedFromUri(uri: Uri, passphrase: String) {
        lifecycleScope.launch {
            try {
                if (passphrase.isBlank()) throw IllegalStateException("Missing passphrase; please retry")
                val count = withContext(Dispatchers.IO) {
                    val stream = contentResolver.openInputStream(uri)
                        ?: throw IllegalArgumentException("Could not read encrypted file")
                    stream.use { viewModel.importEncryptedBackup(passphrase, it) }
                }
                Toast.makeText(this@SettingsActivity, "Decrypted and imported $count notes", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@SettingsActivity, "Decryption/import failed: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                pendingPassphrase = ""
            }
        }
    }

    private fun importHeyTapFromUri(uri: Uri) {
        lifecycleScope.launch {
            try {
                val jsonString = withContext(Dispatchers.IO) {
                    val stream = contentResolver.openInputStream(uri)
                        ?: throw IllegalArgumentException("Could not read file")
                    stream.use { it.bufferedReader(Charsets.UTF_8).readText() }
                }
                val count = viewModel.importHeyTapBackup(jsonString)
                Toast.makeText(this@SettingsActivity, "Imported $count Realme/HeyTap notes", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@SettingsActivity, "HeyTap import failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun promptTextInputDialog(
        title: String,
        message: String? = null,
        initialValue: String = "",
        hint: String? = null,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        positiveLabel: String = "Сохранить",
        onConfirmed: (String) -> Unit
    ) {
        val input = EditText(this).apply {
            this.inputType = inputType
            if (!hint.isNullOrBlank()) this.hint = hint
            if (initialValue.isNotEmpty()) setText(initialValue)
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton(positiveLabel) { _, _ ->
                onConfirmed(input.text.toString().trim())
            }
            .setNegativeButton("Отмена", null)
        if (!message.isNullOrBlank()) {
            builder.setMessage(message)
        }
        builder.show()
    }

    private fun isAllowedEndpointUrl(url: String): Boolean {
        val parsed = Uri.parse(url)
        val scheme = parsed.scheme?.lowercase()
        val host = parsed.host?.lowercase().orEmpty()
        if (scheme == "https" && host.isNotEmpty()) return true
        if (scheme == "http" && (host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2" || host == "10.0.3.2" || host.endsWith(".local"))) {
            return true
        }
        return false
    }

    private fun setupAiSettings() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    prefsRepo.aiApiKeyFlow.collect { key ->
                        binding.tvAiApiKeySummary.text = if (key.isBlank()) {
                            "Не настроено"
                        } else {
                            "Configured (••••${key.takeLast(4)})"
                        }
                    }
                }
                launch {
                    prefsRepo.aiEndpointFlow.collect { endpoint ->
                        binding.tvAiEndpointSummary.text = endpoint
                    }
                }
                launch {
                    prefsRepo.aiModelFlow.collect { model ->
                        binding.tvAiModelSummary.text = model
                    }
                }
            }
        }

        binding.btnAiApiKey.setOnClickListener {
            promptTextInputDialog(
                title = "AI API Key",
                message = "Enter your API key. Leave blank and confirm to disable.",
                hint = "Enter API key (e.g. sk-...)",
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            ) { key ->
                lifecycleScope.launch {
                    prefsRepo.setAiApiKey(key)
                    Toast.makeText(
                        this@SettingsActivity,
                        if (key.isBlank()) "AI helper disabled" else "API key saved",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        binding.btnAiEndpoint.setOnClickListener {
            lifecycleScope.launch {
                val currentEndpoint = prefsRepo.aiEndpointFlow.first()
                promptTextInputDialog(
                    title = "Адрес API",
                    message = "Use HTTPS for cloud endpoints, or http://localhost / 10.0.2.2 for local LLMs.",
                    initialValue = currentEndpoint,
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                ) { url ->
                    if (url.isNotBlank()) {
                        if (!isAllowedEndpointUrl(url)) {
                            Toast.makeText(
                                this@SettingsActivity,
                                "Remote endpoints must use HTTPS; cleartext HTTP is limited to localhost/10.0.2.2/*.local",
                                Toast.LENGTH_LONG
                            ).show()
                        } else {
                            lifecycleScope.launch { prefsRepo.setAiEndpoint(url) }
                        }
                    }
                }
            }
        }

        binding.btnAiModel.setOnClickListener {
            lifecycleScope.launch {
                val currentModel = prefsRepo.aiModelFlow.first()
                promptTextInputDialog(
                    title = "Название модели",
                    message = "e.g. gpt-4o-mini, deepseek-chat, llama-3.1-8b",
                    initialValue = currentModel
                ) { model ->
                    if (model.isNotBlank()) {
                        lifecycleScope.launch { prefsRepo.setAiModel(model) }
                    }
                }
            }
        }
    }

    companion object {
        private const val STATE_PENDING_PASSPHRASE = "state_pending_passphrase"
    }
}
