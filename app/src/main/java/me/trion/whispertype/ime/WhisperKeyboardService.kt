package me.trion.whispertype.ime

import android.Manifest
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.util.Size
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import androidx.annotation.RequiresApi
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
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
        hideSystemImeBar()
    }

    /**
     * Recorded segments are deleted after transcription, but a crash or kill
     * mid-transcription leaves them in the cache; nothing records at this point.
     */
    private fun deleteOrphanedRecordings() {
        cacheDir.listFiles { f -> f.name.startsWith("whisper_segment_") && f.name.endsWith(".wav") }
            ?.forEach { it.delete() }
    }

    /** Android asked us to draw our own keyboard-switch button (API 36+). */
    private var switcherRequested = false
    private var switcherButton: View? = null

    /**
     * Android 16+: hide the strip the system draws under the keyboard (the
     * dismiss arrow and keyboard-switch globe) so the keyboard owns that space,
     * like the globe / mic row on iOS. The system then tells us, through
     * [onCustomImeSwitcherButtonRequestedVisible], when to show our own globe.
     * Older versions keep the system strip.
     */
    private fun hideSystemImeBar() {
        if (Build.VERSION.SDK_INT < 36) return
        window?.window?.insetsController?.hide(WindowInsets.Type.captionBar())
    }

    override fun onCustomImeSwitcherButtonRequestedVisible(visible: Boolean) {
        switcherRequested = visible
        switcherButton?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun bindImeSwitcher(root: View) {
        val button = root.findViewById<View>(R.id.btn_ime_switch)
        switcherButton = button
        button.visibility = if (switcherRequested) View.VISIBLE else View.GONE
        // Tap: next keyboard. Long-press: the full picker, like the system globe.
        button.setOnClickListener {
            haptic()
            // InputMethodService.switchToNextInputMethod is API 28+; minSdk is 26.
            val switched = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && switchToNextInputMethod(false)
            if (!switched) showImePicker()
        }
        button.setOnLongClickListener {
            haptic()
            showImePicker()
            true
        }
    }

    private fun showImePicker() {
        getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
    }

    /** The night flag the current keyboard view was drawn with. */
    private var builtNight: Boolean? = null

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
            AutofillChips.request(keyboardContext())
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
        // A view rebuilt after a fold/unfold or theme change replaces the old one.
        controller?.destroy()
        val themed = keyboardContext()
        builtNight = isNight(themed)
        val root = LayoutInflater.from(themed).inflate(R.layout.keyboard_view, null)
        applyNavBarInset(root)
        bindImeSwitcher(root)
        controller = KeyboardController(
            context = themed,
            root = root,
            scope = serviceScope,
            inputConnectionProvider = { currentInputConnection },
            editorInfoProvider = { currentInputEditorInfo },
            performHaptic = { haptic() },
            requestMicPermission = { hasMicPermission() },
            hideKeyboard = { requestHideSelf(0) },
            clipboardStore = clipboardStore,
        )
        return root
    }

    private fun applyNavBarInset(root: View) {
        val baseBottom = root.paddingBottom
        // Lay out the first frame with the real bottom inset already applied.
        // Otherwise the view is laid out without it and every key jumps up
        // ~32 dp once the real inset arrives.
        var applied = initialBottomInset()
        root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, NavBarInset.bottomPadding(baseBottom, applied))
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val tappable = insets.getInsets(WindowInsetsCompat.Type.tappableElement()).bottom
            applied = NavBarInset.resolveBottomInset(
                navigationBarInsetPx = NavBarInset.clearInset(
                    insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom, tappable, ownsBottomRow(),
                ),
                systemGestureInsetPx = NavBarInset.clearInset(
                    insets.getInsets(WindowInsetsCompat.Type.systemGestures()).bottom, tappable, ownsBottomRow(),
                ),
                navigationBarVisible = insets.isVisible(WindowInsetsCompat.Type.navigationBars()),
                previousInsetPx = applied,
            )
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, NavBarInset.bottomPadding(baseBottom, applied))
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    /** The bottom inset Android already knows for this window (API 30+), before any dispatch. */
    private fun initialBottomInset(): Int {
        if (Build.VERSION.SDK_INT < 30) return 0
        val insets = getSystemService(WindowManager::class.java)?.currentWindowMetrics?.windowInsets ?: return 0
        val tappable = insets.getInsets(WindowInsets.Type.tappableElement()).bottom
        return NavBarInset.effectiveBottomInset(
            NavBarInset.clearInset(insets.getInsets(WindowInsets.Type.navigationBars()).bottom, tappable, ownsBottomRow()),
            NavBarInset.clearInset(insets.getInsets(WindowInsets.Type.systemGestures()).bottom, tappable, ownsBottomRow()),
        )
    }

    /** Android 16+: the keyboard hides the system IME strip and draws its own globe / mic row ([hideSystemImeBar]). */
    private fun ownsBottomRow(): Boolean = Build.VERSION.SDK_INT >= 36

    override fun onEvaluateFullscreenMode(): Boolean = false

    /**
     * The service context, wrapped so the keyboard resolves its light or dark
     * colours from the Keyboard theme setting instead of only the system one.
     */
    private fun keyboardContext(): Context {
        val night = when (prefs?.keyboardTheme) {
            Prefs.THEME_LIGHT -> Configuration.UI_MODE_NIGHT_NO
            Prefs.THEME_DARK -> Configuration.UI_MODE_NIGHT_YES
            else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        }
        val override = Configuration().apply {
            uiMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        }
        return ContextThemeWrapper(this, R.style.Theme_WhisperType_Keyboard).apply {
            applyOverrideConfiguration(override)
        }
    }

    /** The night flag [keyboardContext] would resolve to, without building a context. */
    private fun wantsNight(): Boolean = when (prefs?.keyboardTheme) {
        Prefs.THEME_LIGHT -> false
        Prefs.THEME_DARK -> true
        else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

    private fun isNight(context: Context): Boolean =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES

    override fun onWindowShown() {
        super.onWindowShown()
        hideSystemImeBar()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        // The theme setting or the system dark mode changed since the view was drawn.
        if (builtNight != null && builtNight != wantsNight()) {
            setInputView(onCreateInputView())
        }
        super.onStartInputView(info, restarting)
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
        controller?.onSelectionChanged(newSelStart, newSelEnd)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        controller?.onFinishInput()
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        clipboard?.removePrimaryClipChangedListener(clipListener)
        controller?.destroy()
        controller = null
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
     * The field the keyboard is attached to is private (a password field, or one
     * that opts out of personalized learning such as a browser's private tab).
     * Errs on the side of not capturing when that field is no longer in front.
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

    /** Vibrators and effects are resolved once; every keypress vibrates. */
    private val keyHaptics by lazy { KeyHaptics(this) }

    private fun haptic() {
        val p = prefs ?: return
        if (!p.haptic) return
        keyHaptics.play(p.hapticLevel)
    }
}
