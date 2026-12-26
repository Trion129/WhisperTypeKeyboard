package me.trion.whispertype.settings

import android.net.Uri
import android.os.Bundle
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.trion.whispertype.R
import me.trion.whispertype.util.Prefs
import me.trion.whispertype.voice.LocalAsrEngine
import me.trion.whispertype.voice.ModelCatalog
import me.trion.whispertype.voice.LanguagePolicy
import me.trion.whispertype.voice.ModelDownloader
import me.trion.whispertype.voice.ModelSpec

class SettingsActivity : AppCompatActivity() {
    private lateinit var prefs: Prefs
    private lateinit var downloader: ModelDownloader
    private lateinit var modelStatus: TextView
    private lateinit var modelPicker: Spinner
    private lateinit var languagePicker: Spinner
    private lateinit var btnDownload: Button
    private lateinit var btnUse: Button
    private lateinit var btnImport: Button
    private lateinit var btnDelete: Button
    private lateinit var modelDescription: TextView
    private var updatingLanguagePicker = false
    private var modelChoices: List<ModelSpec> = emptyList()
    private var languageChoices: List<Pair<String, String>> = emptyList()
    private lateinit var progress: ProgressBar
    private var busy = false

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) startImport(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        setUpPages(savedInstanceState)

        prefs = Prefs(this)
        downloader = ModelDownloader(this)

        modelStatus = findViewById(R.id.model_status)
        modelDescription = findViewById(R.id.model_description)
        modelPicker = findViewById(R.id.model_picker)
        languagePicker = findViewById(R.id.language_picker)
        btnDownload = findViewById(R.id.btn_download)
        btnUse = findViewById(R.id.btn_use)
        btnImport = findViewById(R.id.btn_import)
        btnDelete = findViewById(R.id.btn_delete)
        progress = findViewById(R.id.model_progress)

        languagePicker.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: android.view.View?,
                position: Int,
                id: Long
            ) {
                if (updatingLanguagePicker || position != languagePicker.selectedItemPosition) return
                val language = languageChoices.getOrNull(position)?.first ?: return
                val policy = selectedModel().languagePolicy as? LanguagePolicy.Selectable ?: return
                if (prefs.languageFor(selectedModel().id, policy) == language) return
                prefs.setLanguageFor(selectedModel().id, language)
                refreshUi()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        modelPicker.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: android.view.View?,
                position: Int,
                id: Long
            ) {
                refreshUi()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        val themeIds = mapOf(
            Prefs.THEME_SYSTEM to R.id.theme_system,
            Prefs.THEME_LIGHT to R.id.theme_light,
            Prefs.THEME_DARK to R.id.theme_dark,
        )
        findViewById<android.widget.RadioGroup>(R.id.theme_group).apply {
            check(themeIds.getValue(prefs.keyboardTheme))
            setOnCheckedChangeListener { _, checkedId ->
                themeIds.entries.firstOrNull { it.value == checkedId }?.let { prefs.keyboardTheme = it.key }
            }
        }
        findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switch_split).apply {
            isChecked = prefs.splitKeyboard
            setOnCheckedChangeListener { _, checked -> prefs.splitKeyboard = checked }
        }
        val hapticLabel = findViewById<TextView>(R.id.haptic_level_label)
        val hapticLevel = findViewById<android.widget.SeekBar>(R.id.haptic_level)
        val hapticNames = resources.getStringArray(R.array.haptic_levels)
        val preview = me.trion.whispertype.ime.KeyHaptics(this)
        fun showLevel(level: Int) {
            hapticLabel.text = getString(R.string.pref_haptic_level, hapticNames[level])
        }
        findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switch_haptic).apply {
            isChecked = prefs.haptic
            hapticLevel.isEnabled = prefs.haptic
            setOnCheckedChangeListener { _, checked ->
                prefs.haptic = checked
                hapticLevel.isEnabled = checked
            }
        }
        hapticLevel.progress = prefs.hapticLevel
        showLevel(prefs.hapticLevel)
        hapticLevel.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                prefs.hapticLevel = progress
                showLevel(progress)
                preview.play(progress) // feel each step while sliding
            }

            override fun onStartTrackingTouch(bar: android.widget.SeekBar) = Unit
            override fun onStopTrackingTouch(bar: android.widget.SeekBar) = Unit
        })
        findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switch_auto_space).apply {
            isChecked = prefs.autoSpace
            setOnCheckedChangeListener { _, checked -> prefs.autoSpace = checked }
        }
        findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switch_incognito).apply {
            isChecked = prefs.incognito
            setOnCheckedChangeListener { _, checked -> prefs.incognito = checked }
        }
        val clipboardValues = Prefs.CLIPBOARD_OPTIONS
        fun clipboardStore() = me.trion.whispertype.ime.ClipboardStore(java.io.File(filesDir, "clipboard.json"))
        val clipboardDays = findViewById<android.widget.EditText>(R.id.clipboard_days).apply {
            setText(prefs.clipboardDays.toString())
            visibility = if (prefs.clipboardHistory == Prefs.CLIPBOARD_DAYS) android.view.View.VISIBLE else android.view.View.GONE
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    // Saved as typed; out-of-range values are clamped when read.
                    s?.toString()?.toIntOrNull()?.let { prefs.clipboardDays = it }
                }
            })
        }
        findViewById<Spinner>(R.id.clipboard_history).apply {
            adapter = ArrayAdapter(
                this@SettingsActivity,
                android.R.layout.simple_spinner_dropdown_item,
                resources.getStringArray(R.array.clipboard_history_options),
            )
            setSelection(clipboardValues.indexOf(prefs.clipboardHistory))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                    val value = clipboardValues[position]
                    clipboardDays.visibility =
                        if (value == Prefs.CLIPBOARD_DAYS) android.view.View.VISIBLE else android.view.View.GONE
                    if (value == prefs.clipboardHistory) return
                    prefs.clipboardHistory = value
                    // Turning history off also deletes what was kept.
                    if (value == Prefs.CLIPBOARD_OFF) clipboardStore().clear()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        clipboardDays.setOnFocusChangeListener { v, hasFocus ->
            // Show the value actually used once the user leaves the field.
            if (!hasFocus) (v as android.widget.EditText).setText(prefs.clipboardDays.toString())
        }
        findViewById<Button>(R.id.btn_clear_clipboard).setOnClickListener {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setMessage(R.string.confirm_clear_clipboard)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    clipboardStore().clear()
                    Toast.makeText(this, R.string.cleared_clipboard, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        findViewById<Button>(R.id.btn_clear_learned).setOnClickListener {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setMessage(R.string.confirm_clear_learned)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    me.trion.whispertype.ime.UnigramStore(java.io.File(filesDir, "unigrams.json")).clear()
                    Toast.makeText(this, R.string.cleared_learned, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switch_autofill).apply {
            isChecked = prefs.autofillSuggestions
            // Inline suggestions need Android 11.
            isEnabled = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
            setOnCheckedChangeListener { _, checked -> prefs.autofillSuggestions = checked }
        }
        findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switch_double_space).apply {
            isChecked = prefs.doubleSpacePeriod
            setOnCheckedChangeListener { _, checked -> prefs.doubleSpacePeriod = checked }
        }
        findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switch_sentence_caps).apply {
            isChecked = prefs.sentenceCaps
            setOnCheckedChangeListener { _, checked -> prefs.sentenceCaps = checked }
        }
        findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switch_swipe_typing).apply {
            isChecked = prefs.swipeTyping
            setOnCheckedChangeListener { _, checked -> prefs.swipeTyping = checked }
        }
        findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switch_block_offensive).apply {
            isChecked = prefs.blockOffensive
            setOnCheckedChangeListener { _, checked -> prefs.blockOffensive = checked }
        }
        findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switch_enter_new_line).apply {
            isChecked = prefs.enterNewLine
            setOnCheckedChangeListener { _, checked -> prefs.enterNewLine = checked }
        }


        btnDownload.setOnClickListener { startDownload() }
        btnUse.setOnClickListener { useSelected() }
        btnImport.setOnClickListener {
            importLauncher.launch(
                arrayOf("application/zip", "application/x-zip-compressed", "*/*")
            )
        }
        btnDelete.setOnClickListener { deleteSelected() }

        // One-time upgrade from 1.3.x: drop the legacy RTranslator install.
        downloader.purgeLegacyInstall()
        prefs.migrate()

        refreshModelPicker(prefs.activeModelId)

        refreshUi()
    }

    /** Section rows on the main page, the page each opens, and its title. */
    private val pages = listOf(
        Triple(R.id.row_appearance, R.id.page_appearance, R.string.settings_appearance),
        Triple(R.id.row_typing, R.id.page_typing, R.string.settings_typing),
        Triple(R.id.row_voice, R.id.page_voice, R.string.settings_voice),
        Triple(R.id.row_privacy, R.id.page_privacy, R.string.settings_privacy),
    )

    /** The open page's view id; 0 for the main list. */
    private var openPage = 0

    /** Back (gesture or button) on a section page returns to the main list. */
    private val backToMain = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = showPage(0)
    }

    private fun setUpPages(saved: Bundle?) {
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()
        findViewById<TextView>(R.id.settings_version).text = getString(R.string.settings_version, version)
        for ((row, page, _) in pages) findViewById<android.view.View>(row).setOnClickListener { showPage(page) }
        findViewById<android.view.View>(R.id.settings_back).setOnClickListener { showPage(0) }
        onBackPressedDispatcher.addCallback(this, backToMain)
        val restored = saved?.getInt(KEY_PAGE) ?: 0
        showPage(if (pages.any { it.second == restored }) restored else 0)
    }

    private fun showPage(page: Int) {
        openPage = page
        val gone = android.view.View.GONE
        val visible = android.view.View.VISIBLE
        findViewById<android.view.View>(R.id.page_main).visibility = if (page == 0) visible else gone
        for ((_, id, _) in pages) findViewById<android.view.View>(id).visibility = if (id == page) visible else gone
        val title = pages.firstOrNull { it.second == page }?.third ?: R.string.settings_title
        findViewById<TextView>(R.id.settings_title).setText(title)
        findViewById<android.view.View>(R.id.settings_back).visibility = if (page == 0) gone else visible
        backToMain.isEnabled = page != 0
        findViewById<android.widget.ScrollView>(R.id.settings_scroll).scrollTo(0, 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_PAGE, openPage)
    }

    private companion object {
        const val KEY_PAGE = "settings_page"
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun selectedModel() =
        modelChoices.getOrNull(modelPicker.selectedItemPosition)
            ?: ModelCatalog.byId(ModelCatalog.DEFAULT_ID)!!

    private fun selectedId(): String = selectedModel().id

    private fun refreshModelPicker(preferredId: String? = null) {
        val selectedId = preferredId ?: modelChoices.getOrNull(modelPicker.selectedItemPosition)?.id
        val choices = ModelCatalog.entries + listOfNotNull(downloader.modelSpec(ModelCatalog.IMPORT_ID))
        if (choices != modelChoices) {
            modelChoices = choices
            modelPicker.adapter = ArrayAdapter(
                this,
                android.R.layout.simple_spinner_item,
                choices.map { model ->
                    val title = if (model.id == ModelCatalog.IMPORT_ID) {
                        getString(R.string.imported_model_title, model.title)
                    } else model.title
                    if (model.approxSizeMb > 0) "$title (${model.approxSizeMb} MB)" else title
                },
            ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        }
        val index = choices.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 }
            ?: choices.indexOfFirst { it.id == ModelCatalog.DEFAULT_ID }
        if (modelPicker.selectedItemPosition != index) modelPicker.setSelection(index, false)
    }

    private fun refreshLanguagePicker() {
        val policy = selectedModel().languagePolicy
        val selectable = policy as? LanguagePolicy.Selectable
        languageChoices = when (policy) {
            is LanguagePolicy.Selectable ->
                policy.codes
                    .distinct()
                    .map { code ->
                        code to when {
                            code.isEmpty() -> getString(R.string.language_auto_detect)
                            else -> ModelCatalog.languageOptions.firstOrNull { it.code == code }?.title ?: code
                        }
                    }
            is LanguagePolicy.Fixed -> listOf(policy.code to policy.label)
            is LanguagePolicy.Automatic -> listOf("" to policy.label)
        }
        if (languageChoices.isEmpty()) {
            languageChoices = listOf("" to getString(R.string.language_auto_detect))
        }
        val language = selectable?.let { prefs.languageFor(selectedModel().id, it) }
            ?: languageChoices.first().first
        val index = languageChoices.indexOfFirst { it.first == language }.coerceAtLeast(0)
        updatingLanguagePicker = true
        try {
            languagePicker.adapter = ArrayAdapter(
                this,
                android.R.layout.simple_spinner_item,
                languageChoices.map { it.second },
            ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            languagePicker.isEnabled = selectable != null && !busy
            languagePicker.visibility = if (selectable != null) android.view.View.VISIBLE else android.view.View.GONE
            findViewById<android.view.View>(R.id.language_label).visibility = languagePicker.visibility
            findViewById<android.view.View>(R.id.language_help).visibility = languagePicker.visibility
            languagePicker.setSelection(index, false)
        } finally {
            updatingLanguagePicker = false
        }
    }

    private fun refreshUi() {
        refreshModelPicker()
        val selected = selectedModel()
        val active = prefs.activeModelId
        refreshLanguagePicker()
        val importInstalled = downloader.isInstalled(ModelCatalog.IMPORT_ID)

        val state = when {
            active == selected.id && downloader.isInstalled(selected.id) ->
                getString(R.string.model_status_active)
            downloader.isInstalled(selected.id) ->
                getString(R.string.model_status_installed)
            else -> getString(R.string.model_status_not_installed)
        }
        val imported = downloader.modelSpec(ModelCatalog.IMPORT_ID)
        val importState = when {
            active == ModelCatalog.IMPORT_ID && importInstalled ->
                getString(R.string.model_status_active)
            importInstalled -> getString(R.string.model_status_import_installed)
            else -> getString(R.string.model_status_not_installed)
        }
        modelDescription.text = buildString {
            if (selected.description.isNotBlank()) append(selected.description)
            if (selected.id != ModelCatalog.IMPORT_ID && active == ModelCatalog.IMPORT_ID && imported != null) {
                if (isNotEmpty()) append('\n')
                append(getString(R.string.active_import_description, imported.title))
                if (imported.description.isNotBlank()) append(": ").append(imported.description)
            }
        }
        modelStatus.text = if (selected.id == ModelCatalog.IMPORT_ID) {
            "${getString(R.string.imported_model_title, selected.title)}: $state"
        } else {
            "${selected.title}: $state\n${getString(R.string.model_status_import_slot)}: ${imported?.title ?: ""} $importState"
        }

        btnDownload.isEnabled = !busy && !downloader.isInstalled(selected.id)
        btnUse.isEnabled = !busy && downloader.isInstalled(selected.id) && active != selected.id
        btnImport.isEnabled = !busy
        btnDelete.isEnabled = !busy && downloader.isInstalled(selected.id)
    }


    private fun startDownload() {
        val id = selectedId()
        busy = true
        refreshUi()
        progress.visibility = ProgressBar.VISIBLE
        progress.isIndeterminate = true

        lifecycleScope.launch {
            downloader.download(id) { downloaded, total ->
                runOnUiThread {
                    progress.isIndeterminate = total <= 0
                    if (total > 0) {
                        progress.max = 100
                        progress.progress = ((downloaded * 100) / total).toInt()
                    }
                }
            }.let { result ->
                progress.visibility = ProgressBar.GONE
                when (result) {
                    is ModelDownloader.Result.Success -> {
                        prefs.activeModelId = id
                        withContext(Dispatchers.IO) {
                            LocalAsrEngine.releaseAll()
                        }
                        Toast.makeText(
                            this@SettingsActivity,
                            R.string.toast_model_ready,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    is ModelDownloader.Result.Error -> {
                        Toast.makeText(
                            this@SettingsActivity,
                            result.message,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                busy = false
                refreshUi()
            }
        }
    }

    private fun useSelected() {
        val id = selectedId()
        prefs.activeModelId = id
        busy = true
        refreshUi()
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                LocalAsrEngine.releaseAll()
            }
            busy = false
            refreshUi()
        }
    }

    private fun deleteSelected() {
        val selected = selectedId()
        if (!downloader.isInstalled(selected)) return
        val target = selected
        if (prefs.activeModelId == target) prefs.clearActiveModelId()
        busy = true
        refreshUi()
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                LocalAsrEngine.releaseAll()
                downloader.delete(target)
            }
            busy = false
            refreshUi()
        }
    }

    private fun startImport(uri: Uri) {
        busy = true
        refreshUi()
        modelStatus.text = getString(R.string.model_importing)
        progress.visibility = ProgressBar.VISIBLE
        progress.isIndeterminate = true

        lifecycleScope.launch {
            downloader.importFromUri(uri) { copied, total ->
                runOnUiThread {
                    progress.isIndeterminate = total <= 0
                    if (total > 0) {
                        progress.max = 100
                        progress.progress = ((copied * 100) / total).toInt()
                    }
                }
            }.let { result ->
                progress.visibility = ProgressBar.GONE
                when (result) {
                    is ModelDownloader.Result.Success -> {
                        prefs.activeModelId = result.modelId
                        withContext(Dispatchers.IO) {
                            LocalAsrEngine.releaseAll()
                        }
                        refreshModelPicker(result.modelId)
                        Toast.makeText(
                            this@SettingsActivity,
                            R.string.toast_model_ready,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    is ModelDownloader.Result.Error -> {
                        Toast.makeText(
                            this@SettingsActivity,
                            result.message,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                busy = false
                refreshUi()
            }
        }
    }
}
