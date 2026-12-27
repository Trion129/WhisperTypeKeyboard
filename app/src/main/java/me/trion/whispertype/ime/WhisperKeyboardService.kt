package me.trion.whispertype.ime

import android.Manifest
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.util.Size
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import androidx.annotation.RequiresApi
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import me.trion.whispertype.R
import me.trion.whispertype.util.Prefs
import java.io.File

class WhisperKeyboardService : InputMethodService() {
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Main + serviceJob)
    private var controller: KeyboardController? = null

    /** The keyboard's own copy of the text before the cursor; reads are answered from it. */
    private val editorText = EditorTextTracker { controller?.onTextLoaded() }
    private var prefs: Prefs? = null
    private var clipboard: ClipboardManager? = null
    private lateinit var clipboardStore: ClipboardStore

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        capturePrimaryClip()
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        clipboardStore = ClipboardStore(File(filesDir, "clipboard.json"))
        deleteOrphanedRecordings()
        clipboard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.addPrimaryClipChangedListener(clipListener)
        capturePrimaryClip()
    }

    /**
     * Recorded segments are deleted after transcription, but a crash or kill
     * mid-transcription leaves them in the cache; nothing records at this point.
     */
    private fun deleteOrphanedRecordings() {
        cacheDir.listFiles { f -> f.name.startsWith("whisper_segment_") && f.name.endsWith(".wav") }
            ?.forEach { it.delete() }
    }

    /** Bumped per autofill response; chips inflated for an older one are dropped. */
    private var autofillResponse = 0

    /**
     * Android 11+: the autofill service (e.g. Bitwarden) asks how to show its
     * suggestions; answer with chips that fit our strip, unless turned off.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        if (prefs?.autofillSuggestions == false) return null
        return try {
            AutofillChips.request(this)
        } catch (e: Exception) {
            android.util.Log.w("WhisperType", "Inline autofill request failed", e)
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        val ctl = controller ?: return false
        val request = ++autofillResponse
        // Pinned suggestions (e.g. "open vault") go last.
        val suggestions = response.inlineSuggestions.sortedBy { if (it.info.isPinned) 1 else 0 }
        if (suggestions.isEmpty()) {
            ctl.showAutofillChips(emptyList())
            return true
        }
        val height = (AutofillChips.CHIP_HEIGHT_DP * resources.displayMetrics.density).toInt()
        val chips = arrayOfNulls<View>(suggestions.size)
        var pending = suggestions.size
        suggestions.forEachIndexed { i, suggestion ->
            val done = { view: View? ->
                chips[i] = view
                pending--
                if (pending == 0 && request == autofillResponse) controller?.showAutofillChips(chips.filterNotNull())
            }
            try {
                suggestion.inflate(this, Size(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, height), mainExecutor) { done(it) }
            } catch (e: Exception) {
                android.util.Log.w("WhisperType", "Inline suggestion inflate failed", e)
                done(null)
            }
        }
        return true
    }

    override fun onCreateInputView(): View {
        val root = layoutInflater.inflate(R.layout.keyboard_view, null)
        applyNavBarInset(root)
        controller = KeyboardController(
            context = this,
            root = root,
            scope = serviceScope,
            inputConnectionProvider = { editorText.connection(currentInputConnection) },
            editorInfoProvider = { currentInputEditorInfo },
            performHaptic = { haptic() },
            requestMicPermission = { hasMicPermission() },
            clipboardStore = clipboardStore,
        )
        return root
    }

    private fun applyNavBarInset(root: View) {
        val baseBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val navigation = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val gestures = insets.getInsets(WindowInsetsCompat.Type.systemGestures()).bottom
            val bottomInset = NavBarInset.effectiveBottomInset(navigation, gestures)
            v.setPadding(
                v.paddingLeft,
                v.paddingTop,
                v.paddingRight,
                NavBarInset.bottomPadding(baseBottom, bottomInset)
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        editorText.onStartInput(attribute, currentInputConnection)
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        editorText.onKeyboardShown()
        capturePrimaryClip()
        controller?.onStartInput()
        controller?.onClipboardChanged()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // A cursor the user moved: the labels follow once the text there is read.
        controller?.onSelectionChanged(
            newSelStart, newSelEnd,
            refreshLabels = editorText.onSelectionChanged(newSelStart, newSelEnd),
        )
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        controller?.onFinishInputView()
        editorText.onKeyboardHidden()
        super.onFinishInputView(finishingInput)
    }

    /** The field's session ended; unlike onFinishInputView, not called when the keyboard is only hidden. */
    override fun onFinishInput() {
        controller?.onFinishInput()
        editorText.onFinishInput()
        super.onFinishInput()
    }

    override fun onDestroy() {
        clipboard?.removePrimaryClipChangedListener(clipListener)
        controller?.destroy()
        controller = null
        editorText.destroy()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun capturePrimaryClip() {
        val cm = clipboard ?: return
        val clip = cm.primaryClip ?: return
        if (clip.itemCount == 0) return
        if (isSensitive(clip.description)) return
        val p = prefs ?: return
        if (p.incognito || p.clipboardHistory == Prefs.CLIPBOARD_OFF) return
        if (inPrivateField()) return
        val text = clip.getItemAt(0).coerceToText(this)?.toString() ?: return
        clipboardStore.capture(text, System.currentTimeMillis(), p.clipboardMaxAgeMs())
        controller?.onClipboardChanged()
    }

    /**
     * The field the keyboard is attached to is private: a password field, or
     * one that opts out of personalized learning (e.g. a browser's private
     * tab). Errs on the side of not capturing when that field is no longer
     * in front.
     */
    private fun inPrivateField(): Boolean {
        val info = currentInputEditorInfo ?: return false
        if (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return true
        return TypingRules.isPasswordField(info.inputType)
    }

    private fun isSensitive(desc: ClipDescription): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && desc.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true) {
            return true
        }
        return desc.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    /** Vibrator and effects are resolved once; every keypress vibrates. */
    private val keyHaptics by lazy { KeyHaptics(this) }

    private fun haptic() {
        val p = prefs ?: return
        if (!p.haptic) return
        keyHaptics.play(p.hapticLevel)
    }
}
