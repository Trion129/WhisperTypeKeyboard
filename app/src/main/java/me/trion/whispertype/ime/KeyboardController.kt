package me.trion.whispertype.ime

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import me.trion.whispertype.R
import me.trion.whispertype.settings.SettingsActivity
import me.trion.whispertype.util.Prefs
import me.trion.whispertype.voice.AudioRecorder
import me.trion.whispertype.voice.LocalAsrEngine
import me.trion.whispertype.voice.SegmentFile
import me.trion.whispertype.voice.TranscriptPart
import me.trion.whispertype.voice.VadAssets
import me.trion.whispertype.voice.joinTranscriptSegments
import java.io.File
import java.util.Collections

class KeyboardController(
    private val context: Context,
    private val root: View,
    private val scope: CoroutineScope,
    private val inputConnectionProvider: () -> InputConnection?,
    private val editorInfoProvider: () -> EditorInfo?,
    private val performHaptic: () -> Unit,
    private val requestMicPermission: () -> Boolean,
    private val hideKeyboard: () -> Unit,
    private val clipboardStore: ClipboardStore,
) {
    private val prefs = Prefs(context)
    // Declared before init {}, which already styles the status text.
    /** Inter: an open-source face close to iOS's San Francisco (SIL OFL, see NOTICE). */
    private val keyTypeface: android.graphics.Typeface? by lazy {
        try {
            androidx.core.content.res.ResourcesCompat.getFont(context, R.font.inter_regular)
        } catch (_: Exception) {
            null
        }
    }

    private val asr = LocalAsrEngine(context)
    private val recorder = AudioRecorder()
    private val limiter = RecordingLimiter()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val unigramStore = UnigramStore(File(context.filesDir, "unigrams.json"))

    private val statusText: TextView = root.findViewById(R.id.status_text)
    private val settingsBtn: View = root.findViewById(R.id.btn_settings)
    private val hideBtn: View = root.findViewById(R.id.btn_hide)
    private val clipboardBtn: View = root.findViewById(R.id.btn_clipboard)
    private val splitBtn: ImageView = root.findViewById(R.id.btn_split)
    private val incognitoGlyph: View = root.findViewById(R.id.incognito_glyph)
    private val suggestionRow: LinearLayout = root.findViewById(R.id.suggestion_row)
    private val autofillScroll: View = root.findViewById(R.id.autofill_scroll)
    private val autofillRow: LinearLayout = root.findViewById(R.id.autofill_row)
    /** Password-manager chips are showing in place of word suggestions. */
    private var autofillShowing = false
    private val cursorBar: LinearLayout = root.findViewById(R.id.cursor_bar)
    private val panelHost: FrameLayout = root.findViewById(R.id.panel_host)
    private val rows = listOf<LinearLayout>(
        root.findViewById(R.id.row0),
        root.findViewById(R.id.row1),
        root.findViewById(R.id.row2),
        root.findViewById(R.id.row3),
        root.findViewById(R.id.row4)
    )

    private var mode = KeyboardLayout.Mode.LETTERS
    private var shiftState = ShiftState.OFF
    private var autoCapCancelled = false
    private var isListening = false
    private var isTranscribing = false
    private val micButton: ImageView = root.findViewById(R.id.btn_mic)
    private var deleteJob: Runnable? = null
    private var transcribeJob: Job? = null
    private var activePopup: PopupWindow? = null
    private var activeRecording: RecordingSession? = null
    private var lastSpaceAt = 0L
    private var selecting = false
    private var cursorVisible = false
    private var panel: Panel = Panel.NONE
    private var clearArmedUntil = 0L
    private var emojiCatalog: EmojiCatalog? = null
    private val emojiSearchSession = EmojiSearchSession()
    private val emojiSearchEngine by lazy { EmojiSearchEngine(catalog()) }
    private val emojiSuggestionEngine by lazy { EmojiSuggestionEngine(emojiSearchEngine) }
    private val emojiPanelView = EmojiPanelView(context, panelHost)
    private var emojiPanelMode = EmojiPanelMode.BROWSE
    private var activeEmojiGroup = "recents"
    private var suggestionEngine: SuggestionEngine? = null
    private var lastSuggestions: List<SuggestionItem> = emptyList()

    private enum class ShiftState { OFF, ONCE, LOCKED }
    private enum class Panel { NONE, EMOJI, CLIPBOARD }
    private enum class EmojiPanelMode { BROWSE, SEARCH }

    init {
        hideBtn.setOnClickListener {
            performHaptic()
            hideKeyboard()
        }
        settingsBtn.setOnClickListener {
            val intent = Intent(context, SettingsActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
        clipboardBtn.setOnClickListener { togglePanel(Panel.CLIPBOARD) }
        micButton.setOnClickListener {
            performHaptic()
            onMicTapped()
        }
        // White glyph on the red recording disc, normal glyph otherwise.
        micButton.imageTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
            intArrayOf(color(R.color.key_text_on_action), color(R.color.key_text))
        )
        micButton.isSelected = isListening
        splitBtn.setOnClickListener {
            performHaptic()
            prefs.splitKeyboard = !prefs.splitKeyboard
            rebuildKeys()
        }
        statusText.useKeyFont()
        recorder.onBytes = { bytes ->
            mainHandler.post { onRecordingBytes(bytes) }
        }
        buildCursorBar()
        rebuildKeys()
        refreshReadyStatus()
        refreshSuggestions()
    }

    fun onStartInput() {
        autoCapCancelled = false
        if (!isListening && !isTranscribing) {
            refreshReadyStatus()
        }
        // The labels were drawn for the previous field; redraw them for this one
        // so they show the same case a key press will type.
        refreshKeyLabels()
        refreshSuggestions()
        incognitoGlyph.visibility = if (isPrivate()) View.VISIBLE else View.GONE
    }

    fun onFinishInput() {
        if (isListening) cancelCurrentRecording()
        // Chips belong to the field that was just left.
        showAutofillChips(emptyList())
        activePopup?.dismiss()
        activePopup = null
        emojiSearchSession.clear()
        emojiPanelMode = EmojiPanelMode.BROWSE
        mode = KeyboardLayout.Mode.LETTERS
        closePanel()
        rebuildKeys()
    }

    fun destroy() {
        deleteJob?.let { mainHandler.removeCallbacks(it) }
        cancelCurrentRecording()
        activePopup?.dismiss()
        activePopup = null
        recorder.onBytes = null
        recorder.onSegmentFile = null
        recorder.onError = null
        asr.release()
    }

    /** The cursor moved; auto capitalization depends on the text before it. */
    fun onSelectionChanged() {
        refreshKeyLabels()
    }

    fun onClipboardChanged() {
        if (panel == Panel.CLIPBOARD) showClipboardPanel()
    }

    /**
     * Private: incognito, a field that opts out of personalized learning
     * (e.g. a browser's private tab), or any password field.
     */
    private fun isPrivate(): Boolean {
        if (prefs.incognito) return true
        val info = editorInfoProvider() ?: return false
        if (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return true
        return TypingRules.isPasswordField(info.inputType)
    }

    /** Suggestions are off in password fields and fields that ask for none. */
    private fun suggestionsAllowed(): Boolean =
        TypingRules.suggestionsAllowed(editorInfoProvider()?.inputType ?: 0)

    /** Words are learned only outside private and no-suggestion fields. */
    private fun mayLearn(): Boolean = !isPrivate() && suggestionsAllowed()

    private fun fieldVariation(): FieldVariation {
        val info = editorInfoProvider() ?: return FieldVariation.NORMAL
        return TypingRules.fieldVariation(info.inputType)
    }

    private fun refreshReadyStatus() {
        val status = if (asr.isModelReady()) {
            context.getString(R.string.status_ready)
        } else {
            context.getString(R.string.error_no_model)
        }
        setStatus(status, warning = false, showStatus = false)
    }

    private fun rebuildKeys() {
        val emojiSearchActive = isEmojiSearchActive()
        val layout = if (emojiSearchActive) KeyboardLayout.emojiSearch else KeyboardLayout.rowsFor(mode)
        rows[0].visibility = View.GONE
        val hideTypingRows = panel != Panel.NONE && !emojiSearchActive
        for (i in 1..3) {
            rows[i].visibility = if (hideTypingRows) View.GONE else View.VISIBLE
        }
        rows[4].visibility = View.VISIBLE
        panelHost.visibility = if (panel != Panel.NONE) View.VISIBLE else View.GONE
        setPanelHeight(if (emojiSearchActive) SEARCH_PANEL_HEIGHT_DP else BROWSE_PANEL_HEIGHT_DP)
        val wide = KeyboardMetrics.isWide(context)
        val split = wide && prefs.splitKeyboard
        splitBtn.visibility = if (wide) View.VISIBLE else View.GONE
        splitBtn.setImageResource(if (split) R.drawable.ic_merge else R.drawable.ic_split)
        splitBtn.contentDescription =
            context.getString(if (split) R.string.cd_merge else R.string.cd_split)
        val rowHeight = (KeyboardMetrics.rowHeightDp(wide, split) * density()).toInt()
        rows.forEach { row ->
            if (row.layoutParams.height != rowHeight) {
                row.layoutParams = row.layoutParams.apply { height = rowHeight }
            }
        }
        val gap = if (split) KeyboardMetrics.splitGapWeight(context) else 0f

        val mapped: List<List<KeyDef>> = listOf(emptyList<KeyDef>()) +
            if (split) layout.map { KeyboardMetrics.splitRow(it, gap) } else layout
        // Ask the app for the text once, not once per key: each ask is a
        // blocking call that the app answers on its UI thread.
        val uppercase = shouldUppercase()
        rows.forEachIndexed { index, row ->
            row.removeAllViews()
            val keys = mapped.getOrNull(index) ?: return@forEachIndexed
            keys.forEach { key -> row.addView(createKeyView(key, uppercase)) }
        }
        when (panel) {
            Panel.EMOJI -> showEmojiPanel()
            Panel.CLIPBOARD -> showClipboardPanel()
            Panel.NONE -> panelHost.removeAllViews()
        }
    }

    private fun isEmojiSearchActive(): Boolean {
        return panel == Panel.EMOJI && emojiPanelMode == EmojiPanelMode.SEARCH
    }

    private fun refreshKeyLabels() {
        val uppercase = shouldUppercase()
        rows.forEach { row ->
            for (i in 0 until row.childCount) {
                val child = row.getChildAt(i)
                val key = child.tag as? KeyDef ?: continue
                when (key.type) {
                    KeyType.SHIFT, KeyType.ENTER -> styleKey(child, key, uppercase)
                    else -> if (child is Button) child.text = displayLabel(key, uppercase)
                }
            }
        }
    }

    private fun density(): Float = context.resources.displayMetrics.density

    private fun color(res: Int): Int = ContextCompat.getColor(context, res)

    /** iOS-style label text: Inter regular, no Material button tracking or font padding. */
    private fun TextView.useKeyFont() {
        keyTypeface?.let { typeface = it }
        letterSpacing = 0f
        includeFontPadding = false
    }

    private fun themeDrawable(attr: Int): android.graphics.drawable.Drawable? {
        val value = android.util.TypedValue()
        if (!context.theme.resolveAttribute(attr, value, true) || value.resourceId == 0) return null
        return ContextCompat.getDrawable(context, value.resourceId)
    }

    private fun createKeyView(key: KeyDef, uppercase: Boolean): View {
        val density = density()
        val emojiSearchActive = isEmojiSearchActive()
        val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, key.weight)

        if (key.type == KeyType.SPACER) {
            return View(context).apply {
                layoutParams = params
                isClickable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }

        val wide = KeyboardMetrics.isWide(context)
        val rowHeightDp = KeyboardMetrics.rowHeightDp(wide, wide && prefs.splitKeyboard)
        val view: View = if (key.icon) {
            ImageButton(context).apply {
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                val iconDp = if (key.type == KeyType.MODE_EMOJI) 23 else 22
                val vPad = ((rowHeightDp - iconDp) / 2f * density).toInt()
                setPadding((4 * density).toInt(), vPad, (4 * density).toInt(), vPad)
                minimumWidth = 0
                minimumHeight = 0
                when (key.type) {
                    KeyType.BACKSPACE -> setImageResource(R.drawable.ic_backspace)
                    KeyType.MODE_EMOJI -> setImageResource(R.drawable.ic_emoji)
                    else -> Unit
                }
                imageTintList = ColorStateList.valueOf(color(R.color.key_text))
            }
        } else {
            Button(context).apply {
                isAllCaps = false
                useKeyFont()
                textSize = when (key.type) {
                    KeyType.CHAR -> if (wide && !prefs.splitKeyboard) 24f else 22f
                    else -> 15f
                }
                setTextColor(color(R.color.key_text))
                setPadding(0, 0, 0, 0)
                stateListAnimator = null
                elevation = 0f
                minimumWidth = 0
                minimumHeight = 0
                isSingleLine = true
            }
        }

        view.tag = key
        view.layoutParams = params
        styleKey(view, key, uppercase)
        view.contentDescription = when {
            emojiSearchActive && key.type == KeyType.CHAR -> "emoji-search-key-${key.label}"
            emojiSearchActive && key.type == KeyType.SPACE -> "emoji-search-space"
            emojiSearchActive && key.type == KeyType.BACKSPACE -> "emoji-search-backspace"
            key.type == KeyType.CHAR -> "key-${key.label}"
            key.type == KeyType.SPACE -> "key-space"
            key.type == KeyType.MODE_EMOJI -> "key-emoji"
            key.type == KeyType.SHIFT -> "key-shift"
            key.type == KeyType.BACKSPACE -> "key-backspace"
            else -> view.contentDescription
        }

        when (key.type) {
            KeyType.BACKSPACE -> bindBackspace(view)
            KeyType.SPACE -> if (emojiSearchActive) bindPressKey(view, key) else bindSpace(view, key)
            else -> {
                val popups = resolvedPopups(key, uppercase)
                if (popups.isNotEmpty()) {
                    bindKeyWithPopup(view, key)
                } else {
                    bindPressKey(view, key)
                }
            }
        }
        return view
    }

    /**
     * Cap colour, label and glyph for one key. Shift and return change with
     * the shift state and the field, so they are restyled on every refresh.
     */
    private fun styleKey(view: View, key: KeyDef, uppercase: Boolean) {
        val shiftActive = key.type == KeyType.SHIFT &&
            (shiftState != ShiftState.OFF || (mode == KeyboardLayout.Mode.LETTERS && uppercase))
        val enter = if (key.type == KeyType.ENTER) enterStyle() else null
        val chrome = when (key.type) {
            KeyType.ENTER -> if (enter?.second == true) R.drawable.key_background_action else R.drawable.key_background_special
            KeyType.SHIFT -> if (shiftActive) R.drawable.key_background else R.drawable.key_background_special
            KeyType.BACKSPACE, KeyType.MODE_123, KeyType.MODE_ABC,
            KeyType.MODE_SYMBOLS, KeyType.MODE_EMOJI -> R.drawable.key_background_special
            else -> R.drawable.key_background
        }
        val density = density()
        val gapH = (KeyboardMetrics.KEY_GAP_H_DP / 2f * density).toInt()
        val gapV = (KeyboardMetrics.KEY_GAP_V_DP / 2f * density).toInt()
        // setBackground() replaces the padding with the inset's; keep the glyph padding.
        val pad = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
        view.background = InsetDrawable(ContextCompat.getDrawable(context, chrome), gapH, gapV, gapH, gapV)
        view.setPadding(pad[0], pad[1], pad[2], pad[3])

        when {
            key.type == KeyType.SHIFT && view is ImageButton -> {
                view.setImageResource(
                    when {
                        shiftState == ShiftState.LOCKED -> R.drawable.ic_caps_lock
                        shiftActive -> R.drawable.ic_shift_on
                        else -> R.drawable.ic_shift
                    }
                )
                view.imageTintList = ColorStateList.valueOf(color(R.color.key_text))
            }
            key.type == KeyType.ENTER && view is Button && enter != null -> {
                view.text = enter.first
                view.setTextColor(color(if (enter.second) R.color.key_text_on_action else R.color.key_text))
            }
            view is Button -> view.text = displayLabel(key, uppercase)
        }
    }

    /** iOS-style return key: the field's action word, blue when it submits. */
    private fun enterStyle(): Pair<String, Boolean> {
        val info = editorInfoProvider()
        val imeOptions = info?.imeOptions ?: 0
        val inputType = info?.inputType ?: 0
        if (TypingRules.enterAction(imeOptions, inputType, prefs.enterNewLine) != EnterAction.EDITOR_ACTION) {
            return context.getString(R.string.key_return) to false
        }
        return when (imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> context.getString(R.string.key_go) to true
            EditorInfo.IME_ACTION_SEARCH -> context.getString(R.string.key_search) to true
            EditorInfo.IME_ACTION_SEND -> context.getString(R.string.key_send) to true
            EditorInfo.IME_ACTION_DONE -> context.getString(R.string.key_done) to true
            EditorInfo.IME_ACTION_NEXT -> context.getString(R.string.key_next) to false
            else -> context.getString(R.string.key_return) to false
        }
    }

    private fun resolvedPopups(key: KeyDef, uppercase: Boolean = shouldUppercase()): List<String> {
        if (isEmojiSearchActive()) return emptyList()
        if (key.popupLabels.isNotEmpty()) {
            return if (uppercase && key.type == KeyType.CHAR) {
                KeyPopupCatalog.popupsFor(key.label, uppercase = true)
            } else {
                key.popupLabels
            }
        }
        return emptyList()
    }

    private fun displayLabel(key: KeyDef, uppercase: Boolean): String {
        return when (key.type) {
            KeyType.CHAR -> if (uppercase) key.shiftLabel.ifEmpty { key.label.uppercase() } else key.label
            KeyType.SPACE -> context.getString(R.string.key_space)
            else -> key.label
        }
    }

    private fun shouldUppercase(): Boolean {
        if (mode != KeyboardLayout.Mode.LETTERS) return false
        if (shiftState != ShiftState.OFF) return true
        if (!prefs.sentenceCaps || autoCapCancelled) return false
        val before = inputConnectionProvider()?.getTextBeforeCursor(64, 0)?.toString() ?: ""
        return TypingRules.shouldSentenceCap(before, fieldVariation())
    }

    private fun bindBackspace(view: View) {
        var downX = 0f
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    downX = event.x
                    performHaptic()
                    deleteOnce()
                    val repeater = object : Runnable {
                        override fun run() {
                            deleteOnce()
                            mainHandler.postDelayed(this, 50)
                        }
                    }
                    deleteJob = repeater
                    mainHandler.postDelayed(repeater, 400)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    deleteJob?.let { mainHandler.removeCallbacks(it) }
                    deleteJob = null
                    val searchBackspace = isEmojiSearchActive()
                    if (event.action == MotionEvent.ACTION_UP && !searchBackspace && downX - event.x > 48f) {
                        deleteWord()
                    }
                    if (!searchBackspace) refreshSuggestions()
                    true
                }
                else -> false
            }
        }
    }

    private fun bindSpace(view: View, key: KeyDef) {
        var longPressed = false
        val longPress = Runnable {
            longPressed = true
            performHaptic()
            cursorVisible = !cursorVisible
            cursorBar.visibility = if (cursorVisible) View.VISIBLE else View.GONE
            if (!cursorVisible) selecting = false
        }
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    longPressed = false
                    v.isPressed = true
                    v.postDelayed(longPress, 400)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(longPress)
                    v.isPressed = false
                    if (!longPressed) {
                        performHaptic()
                        onKey(key)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(longPress)
                    v.isPressed = false
                    true
                }
                else -> false
            }
        }
    }

    private fun onKey(key: KeyDef) {
        if (routeEmojiSearchKey(key)) return
        val ic = inputConnectionProvider() ?: return
        when (key.type) {
            KeyType.CHAR -> {
                val text = if (shouldUppercase()) {
                    key.shiftLabel.ifEmpty { key.label.uppercase() }
                } else {
                    key.label
                }
                commitTyped(text)
                if (shiftState == ShiftState.ONCE) {
                    shiftState = ShiftState.OFF
                    refreshKeyLabels()
                }
            }
            KeyType.SPACE -> commitSpace()
            KeyType.COMMA -> commitTyped(",")
            KeyType.PERIOD -> commitTyped(".")
            KeyType.ENTER -> {
                learnCurrentWord()
                val imeOptions = editorInfoProvider()?.imeOptions ?: 0
                val inputType = editorInfoProvider()?.inputType ?: 0
                when (TypingRules.enterAction(imeOptions, inputType, prefs.enterNewLine)) {
                    // commitText, not a key event: chat apps can treat KEYCODE_ENTER as "send".
                    EnterAction.NEW_LINE -> ic.commitText("\n", 1)
                    EnterAction.EDITOR_ACTION -> ic.performEditorAction(imeOptions and EditorInfo.IME_MASK_ACTION)
                    EnterAction.KEY_EVENT -> {
                        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                    }
                }
                refreshSuggestions()
            }
            KeyType.SHIFT -> {
                // While auto-capitalize shows capitals, the first tap gives lowercase.
                if (shiftState == ShiftState.OFF && !autoCapCancelled && shouldUppercase()) {
                    autoCapCancelled = true
                } else {
                    autoCapCancelled = false
                    shiftState = when (shiftState) {
                        ShiftState.OFF -> ShiftState.ONCE
                        ShiftState.ONCE -> ShiftState.LOCKED
                        ShiftState.LOCKED -> ShiftState.OFF
                    }
                }
                refreshKeyLabels()
                return
            }
            KeyType.MODE_123 -> {
                mode = KeyboardLayout.Mode.NUMBERS
                closePanel()
                rebuildKeys()
            }
            KeyType.MODE_EMOJI -> {
                mode = KeyboardLayout.Mode.EMOJI
                togglePanel(Panel.EMOJI)
            }
            KeyType.MODE_SYMBOLS -> {
                mode = KeyboardLayout.Mode.SYMBOLS
                closePanel()
                rebuildKeys()
            }
            KeyType.MODE_ABC -> {
                mode = KeyboardLayout.Mode.LETTERS
                closePanel()
                rebuildKeys()
            }
            KeyType.BACKSPACE, KeyType.SPACER -> Unit
        }
        if (autoCapCancelled) {
            autoCapCancelled = false
            refreshKeyLabels()
        }
    }
    private fun routeEmojiSearchKey(key: KeyDef): Boolean {
        if (!isEmojiSearchActive()) return false
        when (key.type) {
            KeyType.CHAR, KeyType.SPACE, KeyType.BACKSPACE -> {
                when (key.type) {
                    KeyType.CHAR -> emojiSearchSession.append(key.label)
                    KeyType.SPACE -> emojiSearchSession.append(" ")
                    else -> emojiSearchSession.backspace()
                }
                // Query edits keep the same key rows, so only the result panel is redrawn.
                showEmojiPanel()
                return true
            }
            KeyType.MODE_EMOJI -> {
                emojiSearchSession.clear()
                emojiPanelMode = EmojiPanelMode.BROWSE
            }
            KeyType.MODE_ABC -> {
                mode = KeyboardLayout.Mode.LETTERS
                closePanel()
            }
            else -> return true
        }
        rebuildKeys()
        return true
    }


    private fun commitTyped(text: String) {
        inputConnectionProvider()?.commitText(text, 1)
        if (text.any { !it.isLetter() }) learnCurrentWord()
        refreshSuggestions()
    }

    private fun commitSpace() {
        val ic = inputConnectionProvider() ?: return
        val now = System.currentTimeMillis()
        val before = ic.getTextBeforeCursor(8, 0)?.toString() ?: ""
        if (prefs.doubleSpacePeriod &&
            now - lastSpaceAt < 500 &&
            TypingRules.shouldDoubleSpacePeriod(before, fieldVariation())
        ) {
            ic.deleteSurroundingText(1, 0)
            ic.commitText(". ", 1)
            lastSpaceAt = 0L
        } else {
            learnCurrentWord()
            ic.commitText(" ", 1)
            lastSpaceAt = now
        }
        refreshSuggestions()
    }

    private fun bindPressKey(view: View, key: KeyDef) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    v.isPressed = true
                    performHaptic()
                    onKey(key)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    true
                }
                else -> true
            }
        }
    }

    private fun bindKeyWithPopup(view: View, key: KeyDef) {
        var longPressed = false
        var highlighted = -1
        // Capture the case before onKey() commits the base letter and consumes
        // ShiftState.ONCE / auto-capitalize, so the popup keeps the right case.
        var uppercaseAtPress = false
        val longPressRunnable = Runnable {
            longPressed = true
            performHaptic()
            showPopupWindow(view, resolvedPopups(key, uppercaseAtPress), replaceLastChar = true)
            highlighted = -1
        }

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    activePopup?.dismiss()
                    longPressed = false
                    highlighted = -1
                    uppercaseAtPress = shouldUppercase()
                    v.isPressed = true
                    performHaptic()
                    onKey(key)
                    v.postDelayed(longPressRunnable, 300)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (longPressed) {
                        highlighted = highlightPopup(event.rawX)
                    } else if (!KeyTouch.insideView(event.x, event.y, v.width, v.height)) {
                        v.removeCallbacks(longPressRunnable)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    v.removeCallbacks(longPressRunnable)
                    v.isPressed = false
                    if (longPressed) {
                        val current = resolvedPopups(key, uppercaseAtPress)
                        val label = if (highlighted in current.indices) current[highlighted] else null
                        if (label != null) {
                            inputConnectionProvider()?.deleteSurroundingText(1, 0)
                            commitPopupText(label)
                        }
                        activePopup?.dismiss()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(longPressRunnable)
                    v.isPressed = false
                    activePopup?.dismiss()
                    true
                }
                else -> true
            }
        }
    }


    private fun highlightPopup(rawX: Float): Int {
        val popup = activePopup ?: return -1
        val content = popup.contentView as? LinearLayout ?: return -1
        var found = -1
        for (i in 0 until content.childCount) {
            val child = content.getChildAt(i)
            val loc = IntArray(2)
            child.getLocationOnScreen(loc)
            val hit = rawX >= loc[0] && rawX <= loc[0] + child.width
            child.isSelected = hit
            if (hit) found = i
        }
        return found
    }

    private fun showPopupWindow(anchor: View, labels: List<String>, replaceLastChar: Boolean = false): PopupWindow {
        activePopup?.dismiss()
        activePopup = null

        val density = context.resources.displayMetrics.density
        val gap = (8 * density).toInt()

        val popupContent = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
            background = GradientDrawable().apply {
                setColor(color(R.color.popup_bg))
                cornerRadius = 10f * density
            }
            elevation = 6f * density
        }

        labels.forEach { label ->
            val btn = TextView(context).apply {
                text = label
                textSize = 22f
                gravity = Gravity.CENTER
                useKeyFont()
                // iOS accent picker: the option under the finger turns blue with a white glyph.
                setTextColor(
                    ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
                        intArrayOf(color(R.color.key_text_on_action), color(R.color.key_text))
                    )
                )
                setPadding((10 * density).toInt(), (6 * density).toInt(), (10 * density).toInt(), (6 * density).toInt())
                background = StateListDrawable().apply {
                    addState(
                        intArrayOf(android.R.attr.state_selected),
                        GradientDrawable().apply {
                            setColor(color(R.color.popup_highlight))
                            cornerRadius = 6f * density
                        }
                    )
                }
                isClickable = true
                isFocusable = false
            }
            popupContent.addView(
                btn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (44 * density).toInt()
                ).apply { setMargins((3 * density).toInt(), 0, (3 * density).toInt(), 0) }
            )
        }

        val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        popupContent.measure(unspecified, unspecified)

        // Shrink the cells when the row is wider than the screen, so no
        // alternate is hidden past the edge (issue #9).
        val windowWidth = root.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val edge = (4 * density).toInt()
        val count = popupContent.childCount
        if (count > 0 && popupContent.measuredWidth > windowWidth - edge * 2) {
            val cellMargin = (3 * density).toInt() * 2
            val natural = (0 until count).maxOf { popupContent.getChildAt(it).measuredWidth }
            val fixed = popupContent.paddingLeft + popupContent.paddingRight + cellMargin * count
            val cell = PopupPlacement.cellWidth(count, natural, fixed, windowWidth - edge * 2)
            for (i in 0 until count) {
                val child = popupContent.getChildAt(i) as TextView
                child.setPadding(0, child.paddingTop, 0, child.paddingBottom)
                child.layoutParams = (child.layoutParams as LinearLayout.LayoutParams).apply { width = cell }
            }
            popupContent.measure(unspecified, unspecified)
        }
        val pw = popupContent.measuredWidth
        val ph = popupContent.measuredHeight

        val popup = PopupWindow(popupContent, pw, ph, false).apply {
            isOutsideTouchable = true
            isTouchable = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            isClippingEnabled = false
            elevation = 6f * density
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            setOnDismissListener { if (activePopup === this) activePopup = null }
        }

        for (i in 0 until popupContent.childCount) {
            val child = popupContent.getChildAt(i)
            val label = labels[i]
            child.setOnClickListener {
                performHaptic()
                // A key popup already committed its base letter on ACTION_DOWN, so
                // replace it; emoji skin-tone popups have nothing to replace.
                if (replaceLastChar) inputConnectionProvider()?.deleteSurroundingText(1, 0)
                commitPopupText(label)
                anchor.isPressed = false
                popup.dismiss()
            }
        }

        val anchorLoc = IntArray(2)
        anchor.getLocationInWindow(anchorLoc)
        val x = PopupPlacement.left(anchorLoc[0], anchor.width, pw, windowWidth, edge)
        val y = anchorLoc[1] - ph - gap
        popup.showAtLocation(root, Gravity.NO_GRAVITY, x, y)

        activePopup = popup
        return popup
    }

    private fun commitPopupText(text: String) {
        inputConnectionProvider()?.commitText(text, 1)
        if (!isPrivate() && text.any { Character.getType(it) == Character.OTHER_SYMBOL.toInt() }) {
            rememberEmoji(text)
        }
        refreshSuggestions()
    }

    private fun deleteOnce() {
        if (isEmojiSearchActive()) {
            emojiSearchSession.backspace()
            showEmojiPanel()
            return
        }
        val ic = inputConnectionProvider() ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            val before = ic.getTextBeforeCursor(32, 0)?.toString().orEmpty()
            val n = TypingRules.previousGraphemeLength(before).coerceAtLeast(1)
            ic.deleteSurroundingText(n, 0)
        }
    }

    private fun deleteWord() {
        val ic = inputConnectionProvider() ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            return
        }
        val before = ic.getTextBeforeCursor(64, 0)?.toString() ?: return
        val n = TypingRules.previousWordLength(before)
        if (n > 0) ic.deleteSurroundingText(n, 0)
    }

    private fun onMicTapped() {
        if (isListening) {
            stopAndTranscribe()
        } else {
            startListening()
        }
    }

    private fun startListening() {
        if (isTranscribing) return
        cancelCurrentRecording()
        if (!requestMicPermission()) {
            setStatus(context.getString(R.string.error_mic_permission), warning = false, showStatus = true)
            return
        }
        if (!asr.isModelReady()) {
            setStatus(context.getString(R.string.error_no_model), warning = false, showStatus = true)
            return
        }
        val session = RecordingSession(scope, asr)
        activeRecording = session
        recorder.onSegmentFile = session::offer
        recorder.onError = { message ->
            session.recordError(message)
            mainHandler.post {
                if (activeRecording === session && !session.cancelled) {
                    setStatus(message, warning = false, showStatus = true)
                    if (isListening) stopAndTranscribe()
                }
            }
        }
        asr.onRecordingStart()
        val maxSegmentMs = asr.currentMaxSegmentMs()
        val vadModel = VadAssets.ensureInstalled(context)
        if (!recorder.start(maxSegmentMs, context.cacheDir, vadModel)) {
            session.cancel()
            activeRecording = null
            setStatus(context.getString(R.string.error_mic_permission), warning = false, showStatus = true)
            return
        }
        isListening = true
        micButton.isSelected = true
        setStatus(context.getString(R.string.status_listening), warning = false, showStatus = true)
        performHaptic()
    }

    private fun onRecordingBytes(bytes: Long) {
        if (!isListening) return
        val elapsedS = (limiter.onBytes(bytes).elapsedMs / 1000L).toInt()
        setStatus(
            context.getString(R.string.status_listening_elapsed, elapsedS),
            warning = false,
            showStatus = true,
        )
    }

    private fun stopAndTranscribe() {
        if (!isListening) return
        isListening = false
        micButton.isSelected = false
        isTranscribing = true
        setStatus(context.getString(R.string.status_transcribing), warning = false, showStatus = true)

        val session = activeRecording ?: run {
            isTranscribing = false
            setStatus(context.getString(R.string.error_no_audio), warning = false, showStatus = true)
            return
        }
        recorder.stop()
        recorder.onSegmentFile = null
        session.close()
        transcribeJob = scope.launch {
            session.worker.join()
            val text = session.transcript()
            val failure = session.failure
            withContext(Dispatchers.Main) {
                if (activeRecording !== session || session.cancelled) return@withContext
                activeRecording = null
                transcribeJob = null
                isTranscribing = false
                when {
                    text.isNotEmpty() -> {
                        commitDictation(text)
                        if (failure != null) {
                            setStatus(
                                context.getString(R.string.status_partial_transcription, failure),
                                warning = false,
                                showStatus = true,
                            )
                        } else {
                            refreshReadyStatus()
                        }
                        refreshSuggestions()
                    }
                    failure != null -> setStatus(failure, warning = false, showStatus = true)
                    else -> setStatus(context.getString(R.string.error_no_audio), warning = false, showStatus = true)
                }
            }
        }
    }

    private fun cancelCurrentRecording() {
        isListening = false
        isTranscribing = false
        micButton.isSelected = false
        recorder.cancel()
        recorder.onSegmentFile = null
        recorder.onError = null
        activeRecording?.cancel()
        activeRecording = null
        transcribeJob?.cancel()
        transcribeJob = null
    }

    private fun commitDictation(text: String) {
        val ic = inputConnectionProvider() ?: return
        var out = text.trim()
        if (out.isEmpty()) return

        val textBefore = ic.getTextBeforeCursor(64, 0)?.toString().orEmpty()
        if (prefs.sentenceCaps) {
            out = TypingRules.matchDictationCase(out, textBefore, fieldVariation())
        }
        val before = textBefore.takeLast(1)
        if (prefs.autoSpace && before.isNotEmpty()) {
            val ch = before[before.length - 1]
            if (!ch.isWhitespace() && ch != '\n') {
                out = " $out"
            }
        }
        ic.commitText(out, 1)
        if (mayLearn()) {
            out.split(Regex("\\W+")).forEach { unigramStore.learn(it) }
        }
        performHaptic()
    }

    private fun setStatus(text: String, warning: Boolean, showStatus: Boolean) {
        statusText.text = text
        statusText.setTextColor(
            ContextCompat.getColor(context, if (warning) R.color.status_warn else R.color.key_text_secondary)
        )
        if (showStatus) {
            statusText.visibility = View.VISIBLE
            suggestionRow.visibility = View.GONE
        } else if (!isListening && !isTranscribing) {
            statusText.visibility = View.GONE
            suggestionRow.visibility = if (autofillShowing) View.GONE else View.VISIBLE
        }
    }

    /**
     * Shows password-manager chips (already inflated autofill surfaces) in the
     * suggestion strip, in place of word suggestions; an empty list hides them.
     */
    fun showAutofillChips(chips: List<View>) {
        autofillRow.removeAllViews()
        // Even margins on both sides keep the row centered.
        val gap = (3 * context.resources.displayMetrics.density).toInt()
        chips.forEach { chip ->
            (chip.parent as? android.view.ViewGroup)?.removeView(chip)
            // The chip arrives sized to what the autofill service measured; keep that.
            val size = chip.layoutParams
            autofillRow.addView(
                chip,
                LinearLayout.LayoutParams(
                    size?.width ?: LinearLayout.LayoutParams.WRAP_CONTENT,
                    size?.height ?: LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    marginStart = gap
                    marginEnd = gap
                },
            )
        }
        autofillShowing = chips.isNotEmpty()
        autofillScroll.visibility = if (autofillShowing) View.VISIBLE else View.GONE
        if (statusText.visibility != View.VISIBLE) {
            suggestionRow.visibility = if (autofillShowing) View.GONE else View.VISIBLE
        }
    }

    private fun engine(): SuggestionEngine {
        suggestionEngine?.let { return it }
        val words = try {
            context.assets.open("dictionary/en.txt").bufferedReader().readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        } catch (_: Exception) {
            emptyList()
        }
        return SuggestionEngine(words).also { suggestionEngine = it }
    }

    private fun currentWord(before: String): String {
        val i = before.indexOfLast { !it.isLetter() }
        return if (i < 0) before else before.substring(i + 1)
    }

    private fun refreshSuggestions() {
        if (isListening || isTranscribing) return
        suggestionRow.removeAllViews()
        if (!suggestionsAllowed()) {
            // Never read or echo the text of a password / no-suggestions field.
            lastSuggestions = emptyList()
            incognitoGlyph.visibility = if (isPrivate()) View.VISIBLE else View.GONE
            return
        }
        val before = inputConnectionProvider()?.getTextBeforeCursor(CURRENT_WORD_CONTEXT_LENGTH, 0)?.toString().orEmpty()
        val prefix = currentWord(before)
        val words = engine().suggest(prefix, unigramStore.snapshot(), 3)
        val emojis = emojiSuggestionEngine.suggest(before, 2)
        lastSuggestions = SuggestionComposer.compose(words, emojis, 3)
        val density = context.resources.displayMetrics.density
        lastSuggestions.forEach { item ->
            val chip = TextView(context).apply {
                when (item) {
                    is SuggestionItem.Word -> text = item.text
                    is SuggestionItem.Emoji -> {
                        text = item.candidate.item.emoji
                        contentDescription = item.candidate.item.name
                    }
                }
                gravity = Gravity.CENTER
                setTextColor(color(R.color.key_text))
                textSize = 16f
                useKeyFont()
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding((8 * density).toInt(), 0, (8 * density).toInt(), 0)
                background = themeDrawable(android.R.attr.selectableItemBackground)
                setOnClickListener { applySuggestion(item) }
            }
            if (suggestionRow.childCount > 0) {
                // Hairline divider between suggestions, like the iOS predictive bar.
                suggestionRow.addView(
                    View(context).apply { setBackgroundColor(color(R.color.suggestion_divider)) },
                    LinearLayout.LayoutParams((1 * density).toInt().coerceAtLeast(1), (20 * density).toInt())
                )
            }
            suggestionRow.addView(
                chip,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            )
        }
        incognitoGlyph.visibility = if (isPrivate()) View.VISIBLE else View.GONE
    }

    private fun applySuggestion(item: SuggestionItem) {
        val ic = inputConnectionProvider() ?: return
        when (item) {
            is SuggestionItem.Word -> {
                val prefix = currentWord(
                    ic.getTextBeforeCursor(CURRENT_WORD_CONTEXT_LENGTH, 0)?.toString().orEmpty()
                )
                if (prefix.isNotEmpty()) ic.deleteSurroundingText(prefix.length, 0)
                ic.commitText(item.text, 1)
                if (mayLearn()) unigramStore.learn(item.text)
            }
            is SuggestionItem.Emoji -> {
                val replacement = item.candidate.replacement
                ic.deleteSurroundingText(replacement.deleteBeforeCursor, 0)
                ic.commitText(replacement.commitText, 1)
                if (!isPrivate()) rememberEmoji(item.candidate.item.emoji)
            }
        }
        refreshSuggestions()
    }

    private fun learnCurrentWord() {
        if (!mayLearn()) return
        val before = inputConnectionProvider()?.getTextBeforeCursor(CURRENT_WORD_CONTEXT_LENGTH, 0)?.toString().orEmpty()
        val word = currentWord(before)
        if (word.length >= 2) unigramStore.learn(word)
    }

    private fun togglePanel(target: Panel) {
        val previousPanel = panel
        panel = if (panel == target) Panel.NONE else target
        if (previousPanel == Panel.EMOJI && panel != Panel.EMOJI) {
            resetEmojiPanel()
        }
        if (panel == Panel.NONE && mode == KeyboardLayout.Mode.EMOJI) {
            mode = KeyboardLayout.Mode.LETTERS
        }
        if (target == Panel.EMOJI && panel == Panel.EMOJI) {
            mode = KeyboardLayout.Mode.EMOJI
        }
        rebuildKeys()
    }

    private fun closePanel() {
        if (panel == Panel.EMOJI) resetEmojiPanel()
        panel = Panel.NONE
        cursorVisible = false
        cursorBar.visibility = View.GONE
        selecting = false
        setPanelHeight(BROWSE_PANEL_HEIGHT_DP)
    }

    private fun resetEmojiPanel() {
        emojiSearchSession.clear()
        emojiPanelMode = EmojiPanelMode.BROWSE
    }

    private fun setPanelHeight(heightDp: Int) {
        val height = (heightDp * context.resources.displayMetrics.density).toInt()
        if (panelHost.layoutParams.height == height) return
        panelHost.layoutParams = panelHost.layoutParams.apply { this.height = height }
    }

    private fun catalog(): EmojiCatalog {
        emojiCatalog?.let { return it }
        val parsed = try {
            context.assets.open("emoji/catalog.json").bufferedReader().use { EmojiCatalog.parse(it.readText()) }
        } catch (_: Exception) {
            EmojiCatalog(EmojiCatalog.DEFAULT_GROUPS, emptyList())
        }
        emojiCatalog = parsed
        return parsed
    }

    private fun rememberEmoji(emoji: String) {
        val next = (listOf(emoji) + prefs.emojiRecents()).distinct().take(24)
        prefs.setEmojiRecents(next)
    }
    private fun commitEmoji(item: EmojiItem) {
        commitPopupText(item.emoji)
        if (!isPrivate()) rememberEmoji(item.emoji)
    }


    private fun showEmojiPanel() {
        val cat = catalog()
        val tones: (View, List<String>) -> Unit = { anchor, variants ->
            showPopupWindow(anchor, variants)
        }
        when (emojiPanelMode) {
            EmojiPanelMode.BROWSE -> emojiPanelView.renderBrowse(
                catalog = cat,
                activeGroup = activeEmojiGroup,
                recents = cat.recents(prefs.emojiRecents()),
                onSearch = {
                    emojiSearchSession.clear()
                    emojiPanelMode = EmojiPanelMode.SEARCH
                    rebuildKeys()
                },
                onGroup = { group ->
                    activeEmojiGroup = group
                    rebuildKeys()
                },
                onEmoji = ::commitEmoji,
                onTones = tones,
            )
            EmojiPanelMode.SEARCH -> emojiPanelView.renderSearch(
                query = emojiSearchSession.query,
                results = emojiSearchEngine.search(emojiSearchSession.query),
                onBack = {
                    emojiSearchSession.clear()
                    emojiPanelMode = EmojiPanelMode.BROWSE
                    rebuildKeys()
                },
                onClear = {
                    emojiSearchSession.clear()
                    rebuildKeys()
                },
                onEmoji = { item ->
                    commitEmoji(item)
                    emojiSearchSession.clear()
                    rebuildKeys()
                },
                onTones = tones,
            )
        }
    }

    private fun showClipboardPanel() {
        panelHost.removeAllViews()
        val density = context.resources.displayMetrics.density
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(context).apply {
            text = context.getString(R.string.clipboard_title)
            setTextColor(ContextCompat.getColor(context, R.color.key_text))
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clear = TextView(context).apply {
            text = context.getString(R.string.clipboard_clear)
            setTextColor(ContextCompat.getColor(context, R.color.key_text_secondary))
            textSize = 13f
            setPadding((8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt())
            setOnClickListener {
                val now = System.currentTimeMillis()
                if (now < clearArmedUntil) {
                    clipboardStore.clear()
                    clearArmedUntil = 0L
                    showClipboardPanel()
                } else {
                    clearArmedUntil = now + 2000
                    text = context.getString(R.string.clipboard_clear_confirm)
                }
            }
        }
        header.addView(title)
        header.addView(clear)
        column.addView(header)

        val items = clipboardStore.snapshot()
        if (items.isEmpty()) {
            val empty = TextView(context).apply {
                text = context.getString(R.string.clipboard_empty)
                setTextColor(ContextCompat.getColor(context, R.color.key_text_secondary))
                gravity = Gravity.CENTER
                setPadding(0, (24 * density).toInt(), 0, 0)
            }
            column.addView(empty)
        } else {
            val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            items.forEach { item ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
                }
                val preview = TextView(context).apply {
                    text = item.text.replace('\n', ' ')
                    setTextColor(ContextCompat.getColor(context, R.color.key_text))
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener {
                        inputConnectionProvider()?.commitText(item.text, 1)
                    }
                }
                val del = TextView(context).apply {
                    text = "×"
                    setTextColor(ContextCompat.getColor(context, R.color.key_text_secondary))
                    textSize = 18f
                    setPadding((10 * density).toInt(), 0, (4 * density).toInt(), 0)
                    setOnClickListener {
                        clipboardStore.delete(item.id)
                        showClipboardPanel()
                    }
                }
                var startX = 0f
                row.setOnTouchListener { _, ev ->
                    when (ev.action) {
                        MotionEvent.ACTION_DOWN -> {
                            startX = ev.x
                            false
                        }
                        MotionEvent.ACTION_UP -> {
                            if (startX - ev.x > 80f) {
                                clipboardStore.delete(item.id)
                                showClipboardPanel()
                                true
                            } else false
                        }
                        else -> false
                    }
                }
                row.addView(preview)
                row.addView(del)
                list.addView(row)
            }
            val scroller = ScrollView(context)
            scroller.addView(list)
            column.addView(scroller, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        panelHost.addView(column, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
    }

    private fun buildCursorBar() {
        cursorBar.removeAllViews()
        val actions = listOf(
            R.string.cursor_word_left to { moveByWord(-1) },
            R.string.cursor_left to { moveBy(KeyEvent.KEYCODE_DPAD_LEFT) },
            R.string.cursor_sel to {
                selecting = !selecting
            },
            R.string.cursor_right to { moveBy(KeyEvent.KEYCODE_DPAD_RIGHT) },
            R.string.cursor_word_right to { moveByWord(1) },
        )
        actions.forEach { (res, action) ->
            val btn = TextView(context).apply {
                text = context.getString(res)
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, R.color.key_text))
                textSize = 13f
                setOnClickListener {
                    performHaptic()
                    action()
                }
            }
            cursorBar.addView(btn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }
    }

    private fun moveBy(code: Int) {
        val ic = inputConnectionProvider() ?: return
        val meta = if (selecting) KeyEvent.META_SHIFT_ON else 0
        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))
        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0, meta))
    }

    private fun moveByWord(dir: Int) {
        val ic = inputConnectionProvider() ?: return
        val before = ic.getTextBeforeCursor(80, 0)?.toString() ?: ""
        val after = ic.getTextAfterCursor(80, 0)?.toString() ?: ""
        val steps = if (dir < 0) {
            TypingRules.previousWordLength(before)
        } else {
            var i = 0
            while (i < after.length && after[i].isWhitespace()) i++
            while (i < after.length && !after[i].isWhitespace()) i++
            i
        }
        val code = if (dir < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(steps) { moveBy(code) }
    }
    private companion object {
        const val CURRENT_WORD_CONTEXT_LENGTH = 64
        const val SEARCH_PANEL_HEIGHT_DP = 112
        const val BROWSE_PANEL_HEIGHT_DP = 162
    }

}

private class RecordingSession(
    scope: CoroutineScope,
    private val asr: LocalAsrEngine,
) {
    private val queue = Channel<SegmentFile>(Channel.UNLIMITED)
    private val queuedFiles = Collections.synchronizedSet(mutableSetOf<File>())
    private val texts = mutableListOf<TranscriptPart>()
    @Volatile var cancelled = false
        private set
    @Volatile var failure: String? = null
        private set

    val worker: Job = scope.launch(Dispatchers.IO) {
        try {
            for (segment in queue) {
                val file = segment.file
                try {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val result = asr.transcribeWav(file)
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    when (result) {
                        is LocalAsrEngine.Result.Success -> if (result.text.isNotBlank()) {
                            texts += TranscriptPart(result.text, segment.startsAfterPause)
                        }
                        is LocalAsrEngine.Result.Error -> if (result.message != "No speech detected" && failure == null) {
                            failure = result.message
                        }
                    }
                } finally {
                    deleteTracked(file)
                }
            }
        } catch (_: CancellationException) {
            // Cancellation invalidates the entire recording session; no result may be committed.
        } finally {
            queue.cancel()
            deleteAllTracked()
        }
    }

    fun offer(segment: SegmentFile) {
        if (cancelled) {
            segment.file.delete()
            return
        }
        queuedFiles.add(segment.file)
        if (queue.trySend(segment).isFailure) deleteTracked(segment.file)
    }

    fun close() {
        queue.close()
    }

    fun cancel() {
        cancelled = true
        queue.cancel()
        deleteAllTracked()
        worker.cancel()
    }

    fun recordError(message: String) {
        if (failure == null) failure = message
    }

    fun transcript(): String = joinTranscriptSegments(texts)

    private fun deleteTracked(file: File) {
        queuedFiles.remove(file)
        file.delete()
    }

    private fun deleteAllTracked() {
        synchronized(queuedFiles) {
            queuedFiles.forEach { it.delete() }
            queuedFiles.clear()
        }
    }
}
