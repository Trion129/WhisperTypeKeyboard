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
import me.trion.whispertype.voice.LiveTranscriber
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
    private var swipeDecoder: SwipeDecoder? = null

    /** Swipe words are decoded here, off the main thread, one at a time (the decoder reuses buffers). */
    private val swipeWorker = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread({
            // The user is waiting for the word: keep this off the slow cores.
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
            r.run()
        }, "WhisperType-Swipe").apply { isDaemon = true }
    }

    /** The touch on a letter key that may turn into a swipe. */
    private class SwipeState(
        val view: View,
        val touch: SwipeTouch,
        /** Characters the touch-down typed (the letter, plus an automatic space); removed if it becomes a swipe. */
        val typedOnDown: Int,
        val uppercase: Boolean,
    )

    private var swipe: SwipeState? = null

    /** When the last letter key went down (event time), unless that touch became a swipe. */
    private var lastLetterDownAt = 0L

    /** Types the space of a space bar that is still held down; null when it is not, or is already typed. */
    private var heldSpace: (() -> Unit)? = null

    /** A finished swipe whose word is being decoded on [swipeWorker]. */
    private class PendingSwipe(val result: java.util.concurrent.Future<List<String>>, val uppercase: Boolean)

    private var pendingSwipe: PendingSwipe? = null

    /**
     * The word the last swipe typed, while the cursor is still right after it.
     * Cleared when the field changes or the cursor moves away, so backspace
     * and the auto-space only act on the word that was just swiped.
     */
    private var lastSwipeWord: String? = null
        set(value) {
            field = value
            swipeCursor = -1
            if (value == null) swipeAlternatives = emptyList()
        }
    private var swipeAlternatives: List<String> = emptyList()

    /** Cursor position right after [lastSwipeWord]; -1 until the editor reports it. */
    private var swipeCursor = -1

    /** Characters the last letter key press committed (the letter plus any automatic space). */
    private var lastCharCommitLength = 0

    private val swipeTrail: SwipeTrail by lazy {
        val c = ContextCompat.getColor(context, R.color.key_text)
        SwipeTrail(
            android.graphics.Color.argb(150, android.graphics.Color.red(c), android.graphics.Color.green(c), android.graphics.Color.blue(c)),
            6f * context.resources.displayMetrics.density,
        ).also { root.overlay.add(it) }
    }

    /** Suggestions refresh after the keystroke's own work, once per burst of keys. */
    private val suggestionsTask = Runnable { refreshSuggestionsNow() }
    /**
     * Suggestions are computed here, off the main thread: a cache-missing emoji
     * search and the first dictionary/emoji index build take 100+ ms on a phone.
     */
    private val suggestWorker = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "WhisperType-Suggest").apply { isDaemon = true }
    }
    /** Bumped per request; results for an older request are dropped. */
    private var suggestionRequest = 0
    private val suggestionChips = ArrayList<TextView>(MAX_SUGGESTIONS)
    private val suggestionDividers = ArrayList<View>(MAX_SUGGESTIONS - 1)
    /** Whether the built keys are the split layout; a settings change rebuilds them. */
    private var builtSplit: Boolean? = null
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
    private var liveSession: LiveTranscriber? = null
    /**
     * The session whose text may still reach the field: the running one, or the
     * one finishing after stop. Cleared on cancel (field left, keyboard hidden),
     * so text decoded or posted late is dropped instead of typed elsewhere.
     */
    private var liveTextOwner: LiveTranscriber? = null
    /** Leading space / case context for the live phrase being composed, fixed when it starts. */
    private var livePhraseStart: String? = null
    private var liveError: String? = null
    /** The live model is still loading: keep "Loading voice model" up instead of the timer. */
    private var liveLoading = false
    private val releaseIdleModel = Runnable {
        if (!isListening && !isTranscribing) scope.launch(Dispatchers.IO) { asr.release() }
    }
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
        // Build the swipe index off the main thread, before the first swipe.
        if (prefs.swipeTyping) swipeWorker.execute { runCatching { swipeDecoder() } }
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
        lastSwipeWord = null
        // A field can turn into a password field in place (restartInput): stop
        // listening. What was said so far is transcribed and, since the field
        // changed, copied to the clipboard instead of typed.
        // Live dictation keeps what it already typed and stops at once.
        if (isListening && isPasswordField()) {
            if (liveTextOwner != null) cancelCurrentRecording() else stopAndTranscribe()
        }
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
        // The field is going away: a swipe still decoding is dropped, not typed elsewhere.
        pendingSwipe = null
        dropSwipe()
        heldSpace = null
        lastSwipeWord = null
        // Leaving the field stops listening but keeps what was said. A recording
        // is transcribed: typed if the user comes back to the same field,
        // otherwise copied. Live dictation keeps the words already shown, and
        // anything still being decoded is dropped so it can't land in another field.
        if (liveTextOwner != null) cancelCurrentRecording() else if (isListening) stopAndTranscribe()
        // Chips belong to the field that was just left.
        showAutofillChips(emptyList())
        activePopup?.dismiss()
        activePopup = null
        val layoutChanged = mode != KeyboardLayout.Mode.LETTERS || panel != Panel.NONE ||
            emojiPanelMode != EmojiPanelMode.BROWSE || builtSplit != currentSplit()
        emojiSearchSession.clear()
        emojiPanelMode = EmojiPanelMode.BROWSE
        mode = KeyboardLayout.Mode.LETTERS
        closePanel()
        // Rebuilding recreates every key view; only do it when the next show needs a different layout.
        if (layoutChanged) rebuildKeys()
    }

    private fun currentSplit(): Boolean = KeyboardMetrics.isWide(context) && prefs.splitKeyboard

    fun destroy() {
        swipeWorker.shutdownNow()
        deleteJob?.let { mainHandler.removeCallbacks(it) }
        mainHandler.removeCallbacks(suggestionsTask)
        mainHandler.removeCallbacks(releaseIdleModel)
        suggestionRequest++
        suggestWorker.shutdownNow()
        cancelCurrentRecording()
        activePopup?.dismiss()
        activePopup = null
        recorder.onBytes = null
        recorder.onSegmentFile = null
        recorder.onError = null
        asr.release()
    }

    /** The cursor moved; auto capitalization depends on the text before it. */
    fun onSelectionChanged(selStart: Int, selEnd: Int) {
        if (lastSwipeWord != null) {
            if (swipeCursor == -1) {
                // Waiting for the editor to report the cursor after the word. A swap
                // deletes and then types, so an update in between is skipped.
                if (selStart == selEnd && swipedWordBeforeCursor()) swipeCursor = selStart
            } else if (selStart != selEnd || selStart != swipeCursor) {
                // The cursor moved away from the swiped word.
                lastSwipeWord = null
            }
        }
        refreshKeyLabels()
    }

    fun onClipboardChanged() {
        if (panel == Panel.CLIPBOARD) showClipboardPanel()
    }

    /**
     * Identity of the focused field: dictation results are only typed into the
     * field they were spoken for. Best effort: two inputs on one web page can
     * share a view id and look the same. Nothing is lost when this is wrong,
     * because a changed field gets the text on the clipboard instead.
     */
    private fun currentFieldKey(): String? = editorInfoProvider()?.let {
        "${it.packageName}|${it.fieldId}|${it.fieldName}|${it.inputType}"
    }

    /** The field a dictation was started in; null when none is running. */
    private var dictationField: String? = null

    /** The dictation was started in a private field: its clip is marked sensitive. */
    private var dictationPrivate = false

    /**
     * True when the user has moved to another field (or app) since the
     * dictation started: its text must not be typed there.
     */
    private fun dictationFieldChanged(): Boolean {
        val target = dictationField ?: return false
        return currentFieldKey() != target
    }

    /**
     * The dictation can't be typed where it was spoken: copy it to the clipboard
     * so it isn't lost, and say so. A dictation from a private field (incognito,
     * password, no personalized learning) is marked sensitive, which keeps it
     * out of the keyboard's clipboard history and hides it in the system preview.
     */
    private fun keepDictation(text: String) {
        val copied = try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText(
                context.getString(R.string.clip_label_dictation),
                text,
            )
            if (dictationPrivate) {
                clip.description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
            cm.setPrimaryClip(clip)
            true
        } catch (_: Exception) {
            false
        }
        setStatus(
            context.getString(if (copied) R.string.status_dictation_copied else R.string.status_dictation_not_copied),
            warning = !copied,
            showStatus = true,
        )
    }

    private fun isPasswordField(): Boolean =
        TypingRules.isPasswordField(editorInfoProvider()?.inputType ?: 0)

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
        builtSplit = split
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
                    else -> if (child is Button) {
                        val label = displayLabel(key, uppercase)
                        if (child.text.toString() != label) child.text = label
                    }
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
        val icon = if (key.type == KeyType.SHIFT) {
            when {
                shiftState == ShiftState.LOCKED -> R.drawable.ic_caps_lock
                shiftActive -> R.drawable.ic_shift_on
                else -> R.drawable.ic_shift
            }
        } else 0
        val label = when {
            key.type == KeyType.ENTER -> enter?.first
            view is Button && key.type != KeyType.SHIFT -> displayLabel(key, uppercase)
            else -> null
        }
        // Shift and return are restyled on every cursor move; skip when the look is unchanged
        // (a new background also costs a layout pass of the whole keyboard).
        val look = "$chrome|$icon|$label|${enter?.second}"
        if (view.getTag(R.id.key_look) == look) return
        view.setTag(R.id.key_look, look)

        val density = density()
        val gapH = (KeyboardMetrics.KEY_GAP_H_DP / 2f * density).toInt()
        val gapV = (KeyboardMetrics.KEY_GAP_V_DP / 2f * density).toInt()
        // setBackground() replaces the padding with the inset's; keep the glyph padding.
        val pad = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
        view.background = InsetDrawable(ContextCompat.getDrawable(context, chrome), gapH, gapV, gapH, gapV)
        view.setPadding(pad[0], pad[1], pad[2], pad[3])

        when {
            key.type == KeyType.SHIFT && view is ImageButton -> {
                view.setImageResource(icon)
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
        val longPress = Runnable {
            heldSpace = null
            performHaptic()
            cursorVisible = !cursorVisible
            cursorBar.visibility = if (cursorVisible) View.VISIBLE else View.GONE
            if (!cursorVisible) selecting = false
        }
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    swipe?.touch?.keepAsTap()
                    heldSpace = {
                        v.removeCallbacks(longPress)
                        performHaptic()
                        onKey(key)
                    }
                    v.postDelayed(longPress, 400)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(longPress)
                    v.isPressed = false
                    typeHeldSpace()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    heldSpace = null
                    v.removeCallbacks(longPress)
                    v.isPressed = false
                    true
                }
                else -> false
            }
        }
    }

    private fun typeHeldSpace() {
        val type = heldSpace ?: return
        heldSpace = null
        type()
    }

    /**
     * Called before a key or suggestion changes the text, so fast typing with
     * two thumbs lands in the order the keys went down: a space still held is
     * typed (it otherwise waits for the lift, for its long press), and so is a
     * swiped word still decoding. A letter still held stays a tap: turning into
     * a swipe now would take back a character that is no longer the last one.
     */
    private fun beforeEdit() {
        typeHeldSpace()
        swipe?.touch?.keepAsTap()
        finishPendingSwipe()
    }

    /** [uppercase]: the case already read for this press, so it is not read twice. */
    private fun onKey(key: KeyDef, uppercase: Boolean? = null) {
        beforeEdit()
        if (routeEmojiSearchKey(key)) return
        val ic = inputConnectionProvider() ?: return
        when (key.type) {
            KeyType.CHAR -> {
                val text = if (uppercase ?: shouldUppercase()) {
                    key.shiftLabel.ifEmpty { key.label.uppercase() }
                } else {
                    key.label
                }
                // A letter right after a swiped word starts a new word.
                val committed = if (text.first().isLetterOrDigit() && swipedWordBeforeCursor()) " $text" else text
                lastSwipeWord = null
                commitTyped(committed)
                lastCharCommitLength = committed.length
                if (shiftState == ShiftState.ONCE) {
                    shiftState = ShiftState.OFF
                    refreshKeyLabels()
                }
            }
            KeyType.SPACE -> { lastSwipeWord = null; commitSpace() }
            KeyType.COMMA -> { lastSwipeWord = null; commitTyped(",") }
            KeyType.PERIOD -> { lastSwipeWord = null; commitTyped(".") }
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
        // Learn the word the punctuation ends before committing it; afterwards
        // the text before the cursor ends in the punctuation and no word is found.
        // An apostrophe continues the word ("don't"), so it does not end one.
        if (text.any { !it.isLetter() && !TypingRules.isApostrophe(it) }) learnCurrentWord()
        inputConnectionProvider()?.commitText(text, 1)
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
            ic.beginBatchEdit()
            ic.deleteSurroundingText(1, 0)
            ic.commitText(". ", 1)
            ic.endBatchEdit()
            lastSpaceAt = 0L
        } else {
            learnCurrentWord()
            if (TypingRules.shouldCapitalizeLoneI(before, fieldVariation(), prefs.sentenceCaps)) {
                // "i" on its own is the pronoun: "i " becomes "I ".
                ic.beginBatchEdit()
                ic.deleteSurroundingText(1, 0)
                ic.commitText("I ", 1)
                ic.endBatchEdit()
            } else {
                ic.commitText(" ", 1)
            }
            lastSpaceAt = now
        }
        refreshSuggestions()
    }

    private fun bindPressKey(view: View, key: KeyDef) {
        var ignored = false
        view.setOnTouchListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) ignored = isSecondFingerMidSwipe(v)
            if (ignored) return@setOnTouchListener true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (isSwiping(v)) return@setOnTouchListener true // a second finger on the swipe's first key
                    v.isPressed = true
                    performHaptic()
                    beforeEdit() // the case depends on the text before this key
                    val uppercase = shouldUppercase()
                    onKey(key, uppercase)
                    swipeDown(v, event, key, uppercase)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    swipeMove(v, event)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    v.isPressed = false
                    swipeUp(v, event)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    swipeCancel(v)
                    true
                }
                else -> true
            }
        }
    }

    /** Swipe typing applies to letters on the letter layout, in ordinary text fields (not passwords, URLs or email). */
    private fun swipeAllowed(key: KeyDef): Boolean =
        prefs.swipeTyping &&
            key.type == KeyType.CHAR &&
            key.label.length == 1 && key.label[0].lowercaseChar() in 'a'..'z' &&
            mode == KeyboardLayout.Mode.LETTERS &&
            panel == Panel.NONE &&
            !isEmojiSearchActive() &&
            !isListening && !isTranscribing &&
            fieldVariation() == FieldVariation.NORMAL

    private fun swipeDown(v: View, event: MotionEvent, key: KeyDef, uppercase: Boolean) {
        val sinceLastLetter = event.eventTime - lastLetterDownAt
        if (key.type == KeyType.CHAR) lastLetterDownAt = event.eventTime
        swipe = null
        if (event.actionMasked != MotionEvent.ACTION_DOWN || !swipeAllowed(key)) return
        val touch = SwipeTouch(
            x = event.rawX,
            y = event.rawY,
            downTime = event.eventTime,
            whileTyping = sinceLastLetter < SWIPE_TUNING.typingMillis,
            tuning = SWIPE_TUNING,
            slop = v.width * SLIDE_KEYS,
            keyGeometry = ::keyGeometry,
        )
        // Two thumbs typing: the next letter goes down before the last one lifts.
        if (otherCharKeyHeld(v)) touch.keepAsTap()
        swipe = SwipeState(v, touch, lastCharCommitLength, uppercase)
    }

    private fun otherCharKeyHeld(v: View): Boolean = rows.any { row ->
        (0 until row.childCount).any { i ->
            val child = row.getChildAt(i)
            child !== v && child.isPressed && (child.tag as? KeyDef)?.type == KeyType.CHAR
        }
    }

    /** Whether the finger that went down on [v] is swiping. */
    private fun isSwiping(v: View): Boolean = swipe?.let { it.view === v && it.touch.isSwipe } == true

    /**
     * A new touch on [v] while another finger is swiping: that touch types
     * nothing. A swipe whose key is gone, or was pressed anew, ended unseen.
     */
    private fun isSecondFingerMidSwipe(v: View): Boolean {
        val s = swipe ?: return false
        if (!s.touch.isSwipe) return false
        if (s.view !== v && s.view.isAttachedToWindow) return true
        dropSwipe()
        return false
    }

    /** Tracks the touch; true once it is a swipe (the key's tap and long press are then off). */
    private fun swipeMove(v: View, event: MotionEvent): Boolean {
        val s = swipe ?: return false
        if (s.view !== v) return false
        val touch = s.touch
        val wasSwipe = touch.isSwipe
        var drawn = touch.count
        // Offsets between this view's coordinates and the screen, for historical points.
        val ox = event.rawX - event.x
        val oy = event.rawY - event.y
        for (h in 0 until event.historySize) {
            touch.add(event.getHistoricalX(h) + ox, event.getHistoricalY(h) + oy, event.getHistoricalEventTime(h))
        }
        if (!touch.add(event.rawX, event.rawY, event.eventTime)) return false
        val origin = IntArray(2).also { root.getLocationOnScreen(it) }
        if (!wasSwipe) {
            // It is a swipe: take back what the touch-down typed.
            v.isPressed = false
            activePopup?.dismiss()
            lastSwipeWord = null
            lastLetterDownAt = 0L
            inputConnectionProvider()?.deleteSurroundingText(s.typedOnDown, 0)
            swipeTrail.setBounds(0, 0, root.width, root.height)
            swipeTrail.start(touch.xs[0] - origin[0], touch.ys[0] - origin[1])
            drawn = 1
        }
        for (i in drawn until touch.count) swipeTrail.lineTo(touch.xs[i] - origin[0], touch.ys[i] - origin[1])
        return true
    }

    /** Whether the touch on [v] has slid too far to be a long press. */
    private fun hasSlid(v: View): Boolean =
        swipe?.let { it.view === v && it.touch.farthest >= v.width * SLIDE_KEYS } == true

    /** Ends the touch; true if it was a swipe (and its word has been typed). */
    private fun swipeUp(v: View, event: MotionEvent): Boolean {
        val s = swipe ?: return false
        // Another finger lifted: the touch on s.view goes on.
        if (s.view !== v) return false
        val swiped = swipeMove(v, event)
        swipe = null
        if (!swiped) return false
        swipeTrail.fadeOut()
        val touch = s.touch
        val geometry = keyGeometry() ?: return true
        val learned = unigramStore.snapshot()
        if (swipeWorker.isShutdown) return true
        // Decode off the main thread so a long word never stalls a frame; the
        // word is typed when ready, or as soon as the next key needs it.
        val task = java.util.concurrent.FutureTask {
            try {
                swipeDecoder().decode(touch.xs, touch.ys, touch.count, geometry, learned)
            } catch (_: Exception) {
                emptyList()
            }
        }
        val pending = PendingSwipe(task, s.uppercase)
        pendingSwipe = pending
        swipeWorker.execute {
            task.run()
            mainHandler.post { if (pendingSwipe === pending) finishPendingSwipe() }
        }
        return true
    }

    /**
     * Types the pending swipe's word now, waiting briefly for the decode if
     * needed: called before anything else edits the text, so the swiped word
     * always lands before what follows it.
     */
    private fun finishPendingSwipe() {
        val pending = pendingSwipe ?: return
        pendingSwipe = null
        val words = try {
            pending.result.get(SWIPE_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            emptyList()
        }
        if (words.isNotEmpty()) commitSwipe(words, pending.uppercase)
    }

    /** Forgets the touch on [v], if it is the one being tracked. */
    private fun swipeCancel(v: View) {
        if (swipe?.view === v) dropSwipe()
    }

    private fun dropSwipe() {
        val s = swipe ?: return
        swipe = null
        if (s.touch.isSwipe) swipeTrail.fadeOut()
    }

    /** Screen-space centres of the letter keys on the current layout. */
    private fun keyGeometry(): SwipeDecoder.KeyGeometry? {
        val xs = FloatArray(26) { Float.NaN }
        val ys = FloatArray(26) { Float.NaN }
        var width = 0
        val loc = IntArray(2)
        for (row in rows) {
            for (i in 0 until row.childCount) {
                val child = row.getChildAt(i)
                val key = child.tag as? KeyDef ?: continue
                if (key.type != KeyType.CHAR || key.label.length != 1) continue
                val letter = key.label[0].lowercaseChar()
                if (letter !in 'a'..'z' || child.width == 0) continue
                child.getLocationOnScreen(loc)
                xs[letter - 'a'] = loc[0] + child.width / 2f
                ys[letter - 'a'] = loc[1] + child.height / 2f
                if (width == 0) width = child.width
            }
        }
        if (width == 0) return null
        return SwipeDecoder.KeyGeometry(xs, ys, width.toFloat())
    }

    /** Types the best swiped word (a space first if needed); the others become suggestions. */
    private fun commitSwipe(words: List<String>, uppercase: Boolean) {
        val ic = inputConnectionProvider() ?: return
        val cased = words.map { word ->
            when {
                shiftState == ShiftState.LOCKED -> word.uppercase()
                uppercase -> word.replaceFirstChar { it.uppercaseChar() }
                else -> word
            }
        }
        val before = ic.getTextBeforeCursor(1, 0)?.toString().orEmpty()
        ic.beginBatchEdit()
        if (before.isNotEmpty() && TypingRules.needsSpaceBeforeWord(before.last())) {
            learnCurrentWord()
            ic.commitText(" ", 1)
        }
        ic.commitText(cased[0], 1)
        ic.endBatchEdit()
        if (shiftState == ShiftState.ONCE) {
            shiftState = ShiftState.OFF
            refreshKeyLabels()
        }
        lastSwipeWord = cased[0]
        swipeAlternatives = cased
        refreshSuggestions()
    }

    /** Whether [word] (default: the last swiped word) is still right before the cursor. */
    private fun swipedWordBeforeCursor(word: String? = lastSwipeWord): Boolean {
        if (word.isNullOrEmpty()) return false
        val before = inputConnectionProvider()?.getTextBeforeCursor(word.length + 1, 0)?.toString() ?: return false
        return before.endsWith(word)
    }

    @Synchronized
    private fun swipeDecoder(): SwipeDecoder {
        swipeDecoder?.let { return it }
        fun lines(path: String) = try {
            context.assets.open(path).bufferedReader().readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
        } catch (_: Exception) {
            emptyList()
        }
        return SwipeDecoder(lines("dictionary/en.txt"), lines("dictionary/swipe_blocklist.txt").toSet())
            .also { swipeDecoder = it }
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

        var ignored = false
        view.setOnTouchListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) ignored = isSecondFingerMidSwipe(v)
            if (ignored) return@setOnTouchListener true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (isSwiping(v)) return@setOnTouchListener true // a second finger on the swipe's first key
                    activePopup?.dismiss()
                    longPressed = false
                    highlighted = -1
                    v.isPressed = true
                    performHaptic()
                    beforeEdit() // the case depends on the text before this key
                    uppercaseAtPress = shouldUppercase()
                    onKey(key, uppercaseAtPress)
                    swipeDown(v, event, key, uppercaseAtPress)
                    v.postDelayed(longPressRunnable, 300)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (longPressed) {
                        highlighted = highlightPopup(event.rawX)
                    } else if (swipeMove(v, event)) {
                        v.removeCallbacks(longPressRunnable)
                    } else if (hasSlid(v) || !KeyTouch.insideView(event.x, event.y, v.width, v.height)) {
                        v.removeCallbacks(longPressRunnable)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    v.removeCallbacks(longPressRunnable)
                    v.isPressed = false
                    if (!longPressed && swipeUp(v, event)) return@setOnTouchListener true
                    swipeCancel(v)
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
                    swipeCancel(v)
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
        beforeEdit()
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
            val swiped = lastSwipeWord
            lastSwipeWord = null
            if (swiped != null && swipedWordBeforeCursor(swiped)) {
                // Backspace right after a swipe deletes the whole word.
                ic.deleteSurroundingText(swiped.length, 0)
                return
            }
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
        if (asr.isStreamingModel()) {
            startLive()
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
        dictationField = currentFieldKey()
        dictationPrivate = isPrivate()
        micButton.isSelected = true
        setStatus(context.getString(R.string.status_listening), warning = false, showStatus = true)
        performHaptic()
    }

    /** Live dictation: words appear (underlined) while speaking and lock in at pauses. */
    private fun startLive() {
        // The model (~650 MB) loads on the first mic press and stays warm for a
        // while after the last dictation; audio is held while it loads.
        mainHandler.removeCallbacks(releaseIdleModel)
        val loading = asr.loadedStreamingEngine() == null
        liveLoading = loading
        lateinit var session: LiveTranscriber
        session = LiveTranscriber(
            asr = asr,
            onText = { text, final ->
                mainHandler.post { if (liveTextOwner === session) onLiveText(text, final) }
            },
            onReady = {
                mainHandler.post {
                    liveLoading = false
                    if (isListening) setStatus(context.getString(R.string.status_listening), warning = false, showStatus = true)
                }
            },
            onError = { message ->
                mainHandler.post {
                    if (liveTextOwner !== session) return@post
                    liveError = message
                    setStatus(message, warning = false, showStatus = true)
                    if (isListening) stopAndTranscribe()
                }
            },
            onFinished = {
                mainHandler.post {
                    if (liveTextOwner !== session) return@post
                    liveTextOwner = null
                    // After an error the last phrase isn't flushed: keep what is shown
                    // instead of leaving it composing, where the next key would replace it.
                    finishLivePhrase()
                    liveLoading = false
                    if (liveSession != null) return@post
                    isTranscribing = false
                    scheduleModelRelease()
                    val error = liveError
                    if (error != null) setStatus(error, warning = false, showStatus = true) else refreshReadyStatus()
                    refreshSuggestions()
                }
            },
        )
        liveSession = session
        liveTextOwner = session
        livePhraseStart = null
        liveError = null
        recorder.onSegmentFile = null
        recorder.onPcm = session::accept
        recorder.onError = { message ->
            mainHandler.post {
                setStatus(message, warning = false, showStatus = true)
                if (isListening) stopAndTranscribe()
            }
        }
        if (!recorder.start(asr.currentMaxSegmentMs(), context.cacheDir, segmented = false)) {
            recorder.onPcm = null
            session.cancel()
            liveSession = null
            liveTextOwner = null
            setStatus(context.getString(R.string.error_mic_permission), warning = false, showStatus = true)
            return
        }
        isListening = true
        micButton.isSelected = true
        setStatus(
            context.getString(if (loading) R.string.status_loading_voice_model else R.string.status_listening),
            warning = false,
            showStatus = true,
        )
        performHaptic()
    }

    private fun scheduleModelRelease() {
        mainHandler.removeCallbacks(releaseIdleModel)
        mainHandler.postDelayed(releaseIdleModel, IDLE_MODEL_RELEASE_MS)
    }

    /** Locks in a phrase that is still composing (underlined), keeping its text. */
    private fun finishLivePhrase() {
        if (livePhraseStart != null) inputConnectionProvider()?.finishComposingText()
        livePhraseStart = null
    }

    /** Shows the live phrase as composing text; a final phrase is committed. */
    private fun onLiveText(text: String, final: Boolean) {
        val ic = inputConnectionProvider() ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            if (final && livePhraseStart != null) ic.commitText("", 1)
            livePhraseStart = null
            return
        }
        // Spacing and sentence case are decided from the text before the phrase,
        // read once while nothing is composing.
        val before = livePhraseStart ?: (ic.getTextBeforeCursor(64, 0)?.toString().orEmpty()).also {
            livePhraseStart = it
        }
        var out = if (prefs.sentenceCaps) TypingRules.matchDictationCase(trimmed, before, fieldVariation()) else trimmed
        val last = before.lastOrNull()
        if (prefs.autoSpace && last != null && !last.isWhitespace()) out = " $out"
        if (final) {
            ic.commitText(out, 1)
            livePhraseStart = null
            if (mayLearn()) out.split(Regex("\\W+")).forEach { unigramStore.learn(it) }
        } else {
            ic.setComposingText(out, 1)
        }
    }

    private fun onRecordingBytes(bytes: Long) {
        if (!isListening || liveLoading) return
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

        liveSession?.let { live ->
            recorder.stop()
            recorder.onPcm = null
            liveSession = null
            live.finish()
            return
        }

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
                        // Copied instead of typed (field changed): keep that notice instead of "Ready".
                        if (!commitDictation(text)) return@withContext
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
        recorder.onPcm = null
        recorder.onError = null
        if (liveSession != null) scheduleModelRelease()
        liveSession?.cancel()
        liveSession = null
        liveTextOwner = null
        liveLoading = false
        // Keep whatever was already shown rather than deleting it.
        finishLivePhrase()
        activeRecording?.cancel()
        activeRecording = null
        transcribeJob?.cancel()
        transcribeJob = null
    }

    /**
     * Types the transcript into the dictation's field. Returns false when the
     * field changed (or there is none) and the text went to the clipboard.
     */
    private fun commitDictation(text: String): Boolean {
        var out = text.trim()
        if (out.isEmpty()) return true
        val ic = inputConnectionProvider()
        if (ic == null || dictationFieldChanged()) {
            dictationField = null
            keepDictation(out)
            return false
        }
        dictationField = null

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
        return true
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
        val gap = (3 * density()).toInt()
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

    @Synchronized
    private fun engine(): SuggestionEngine {
        suggestionEngine?.let { return it }
        val words = try {
            context.assets.open("dictionary/en.txt").bufferedReader().readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        } catch (_: Exception) {
            emptyList()
        }
        val offensive = try {
            context.assets.open("dictionary/en_offensive.txt").bufferedReader().readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toSet()
        } catch (_: Exception) {
            emptySet()
        }
        return SuggestionEngine(words, offensive).also { suggestionEngine = it }
    }

    private fun currentWord(before: String): String = TypingRules.currentWord(before)

    /**
     * Schedules a suggestion refresh after the current touch event, so a
     * keystroke's letter and pressed state draw first; a burst of fast keys
     * coalesces into one refresh.
     */
    private fun refreshSuggestions() {
        mainHandler.removeCallbacks(suggestionsTask)
        mainHandler.post(suggestionsTask)
    }

    private fun refreshSuggestionsNow() {
        if (isListening || isTranscribing) return
        if (!suggestionsAllowed()) {
            // Never read or echo the text of a password / no-suggestions field.
            // Also invalidate any in-flight suggestion job from the previous field.
            suggestionRequest++
            showSuggestions(emptyList())
            return
        }
        // Read the text on the main thread (InputConnection), compute in the background.
        val before = inputConnectionProvider()?.getTextBeforeCursor(CURRENT_WORD_CONTEXT_LENGTH, 0)?.toString().orEmpty()
        // Right after a swipe: the other likely words, the typed one in the middle (tap to swap).
        val swiped = lastSwipeWord
        if (swiped != null && before.endsWith(swiped) && swipeAlternatives.size > 1) {
            suggestionRequest++ // drop any background result still on its way
            val others = swipeAlternatives.filter { it != swiped }
            val words = listOfNotNull(others.getOrNull(0), swiped, others.getOrNull(1))
            showSuggestions(SuggestionComposer.compose(words, emptyList(), MAX_SUGGESTIONS))
            return
        }
        val request = ++suggestionRequest
        val allowOffensive = !prefs.blockOffensive
        if (suggestWorker.isShutdown) return
        suggestWorker.execute {
            val items = try {
                val words = engine().suggest(
                    currentWord(before),
                    unigramStore.snapshot(),
                    MAX_SUGGESTIONS,
                    allowOffensive = allowOffensive,
                )
                val emojis = emojiSuggestionEngine.suggest(before, 2)
                SuggestionComposer.compose(words, emojis, MAX_SUGGESTIONS)
            } catch (_: Exception) {
                emptyList()
            }
            mainHandler.post {
                if (request == suggestionRequest && !isListening && !isTranscribing) showSuggestions(items)
            }
        }
    }

    private fun showSuggestions(items: List<SuggestionItem>) {
        lastSuggestions = items
        ensureSuggestionChips()
        // Reuse the same chips: only text and visibility change, no views are added.
        suggestionChips.forEachIndexed { i, chip ->
            val item = lastSuggestions.getOrNull(i)
            if (item == null) {
                if (chip.visibility != View.GONE) chip.visibility = View.GONE
            } else {
                val label = when (item) {
                    is SuggestionItem.Word -> item.text
                    is SuggestionItem.Emoji -> item.candidate.item.emoji
                }
                if (chip.text.toString() != label) chip.text = label
                chip.contentDescription = (item as? SuggestionItem.Emoji)?.candidate?.item?.name
                chip.tag = item
                if (chip.visibility != View.VISIBLE) chip.visibility = View.VISIBLE
            }
        }
        suggestionDividers.forEachIndexed { i, divider ->
            val show = lastSuggestions.size > i + 1
            val want = if (show) View.VISIBLE else View.GONE
            if (divider.visibility != want) divider.visibility = want
        }
        val glyph = if (isPrivate()) View.VISIBLE else View.GONE
        if (incognitoGlyph.visibility != glyph) incognitoGlyph.visibility = glyph
    }

    private fun ensureSuggestionChips() {
        if (suggestionChips.isNotEmpty()) return
        val density = context.resources.displayMetrics.density
        suggestionRow.removeAllViews()
        repeat(MAX_SUGGESTIONS) { i ->
            if (i > 0) {
                // Hairline divider between suggestions, like the iOS predictive bar.
                val divider = View(context).apply {
                    setBackgroundColor(color(R.color.suggestion_divider))
                    visibility = View.GONE
                }
                suggestionDividers += divider
                suggestionRow.addView(
                    divider,
                    LinearLayout.LayoutParams((1 * density).toInt().coerceAtLeast(1), (20 * density).toInt())
                )
            }
            val chip = TextView(context).apply {
                gravity = Gravity.CENTER
                setTextColor(color(R.color.key_text))
                textSize = 16f
                useKeyFont()
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding((8 * density).toInt(), 0, (8 * density).toInt(), 0)
                background = themeDrawable(android.R.attr.selectableItemBackground)
                visibility = View.GONE
                setOnClickListener { v -> (v.tag as? SuggestionItem)?.let(::applySuggestion) }
            }
            suggestionChips += chip
            suggestionRow.addView(chip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }
    }

    private fun applySuggestion(item: SuggestionItem) {
        beforeEdit()
        val ic = inputConnectionProvider() ?: return
        when (item) {
            is SuggestionItem.Word -> {
                val prefix = currentWord(
                    ic.getTextBeforeCursor(CURRENT_WORD_CONTEXT_LENGTH, 0)?.toString().orEmpty()
                )
                val swapping = lastSwipeWord != null && swipedWordBeforeCursor()
                if (prefix.isNotEmpty()) ic.deleteSurroundingText(prefix.length, 0)
                ic.commitText(item.text, 1)
                if (mayLearn()) unigramStore.learn(item.text)
                // Swapping a swiped word: the new one still deletes whole / gets a space before the next letter.
                lastSwipeWord = if (swapping) item.text else null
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
        // Inner apostrophes belong to the word, so "don't" is never learned as "don"
        // (UnigramStore skips words with an apostrophe); a trailing one ("dogs'") is dropped.
        val word = TypingRules.wordToLearn(before)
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

    @Synchronized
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

        val items = clipboardStore.snapshot(System.currentTimeMillis(), prefs.clipboardMaxAgeMs())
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

        /** Longest the next key waits for a swipe still decoding (decodes take a few ms). */
        const val SWIPE_WAIT_MS = 300L

        val SWIPE_TUNING = SwipeTouch.Tuning()

        /** A touch that slid this many key widths is no longer a long press (and may be a swipe). */
        const val SLIDE_KEYS = 0.5f
        const val MAX_SUGGESTIONS = 3
        /** Keep the live model loaded this long after the last dictation. */
        const val IDLE_MODEL_RELEASE_MS = 15 * 60_000L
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
