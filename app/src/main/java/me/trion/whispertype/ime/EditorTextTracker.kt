package me.trion.whispertype.ime

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import java.util.concurrent.Executors

/**
 * Keeps an [EditorText] in step with the focused field, and hands out an
 * InputConnection that answers reads from it. The app is only asked while the
 * keyboard waits when the copy cannot answer; otherwise the text is checked on
 * a background thread once typing pauses.
 *
 * [onTextLoaded]: a background read found text the copy did not have, or ended
 * the wait that [onSelectionChanged] announced.
 */
class EditorTextTracker(private val onTextLoaded: () -> Unit) {
    private val text = EditorText()
    private val handler = Handler(Looper.getMainLooper())
    private val reader = Executors.newSingleThreadExecutor { r ->
        Thread(r, "WhisperType-EditorText").apply { isDaemon = true }
    }
    private val check = Runnable { readInBackground() }

    private var target: InputConnection? = null
    private var tracked: InputConnection? = null

    /** Off for password fields (never keep a copy of one) and raw views, which have no text to read. */
    private var enabled = false

    /**
     * The keyboard is not showing. Its field may close without a call to
     * [onFinishInput], and only the app's own answer (none) tells: the copy
     * would hide that, and a dictation typed there would be lost.
     */
    private var hidden = false

    fun onStartInput(info: EditorInfo?, raw: InputConnection?) {
        val inputType = info?.inputType ?: 0
        enabled = info != null && !TypingRules.isPasswordField(inputType) &&
            TypingRules.fieldVariation(inputType) != FieldVariation.RAW
        attach(raw)
        if (!enabled || info == null) return
        val before = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            info.getInitialTextBeforeCursor(READ_LENGTH, 0)
        } else {
            null
        }
        text.start(before, READ_LENGTH, info.initialSelStart, info.initialSelEnd)
        checkAfter(if (before == null) 0L else CHECK_DELAY_MS)
    }

    fun onFinishInput() {
        enabled = false
        attach(null)
    }

    fun onKeyboardShown() {
        hidden = false
    }

    fun onKeyboardHidden() {
        hidden = true
    }

    /** The connection to edit and read [raw] through. */
    fun connection(raw: InputConnection?): InputConnection? {
        if (raw == null || !enabled) return raw
        if (hidden) {
            // An edit made through [raw] is not applied to the copy.
            text.forget()
            return raw
        }
        if (raw !== target) attach(raw)
        return tracked
    }

    /** False when the cursor went somewhere our edits do not explain; [onTextLoaded] follows once the read is done. */
    fun onSelectionChanged(start: Int, end: Int): Boolean {
        if (!enabled || text.onSelection(start, end)) return true
        checkAfter(0L)
        return false
    }

    fun destroy() {
        onFinishInput()
        reader.shutdownNow()
    }

    private fun attach(raw: InputConnection?) {
        handler.removeCallbacks(check)
        text.start(null, 0, -1, -1)
        target = raw
        tracked = raw?.let { Tracked(it) }
    }

    private fun checkAfter(delayMs: Long) {
        handler.removeCallbacks(check)
        handler.postDelayed(check, delayMs)
    }

    private fun readInBackground() {
        val from = target ?: return
        if (!enabled || reader.isShutdown) return
        val version = text.version
        reader.execute {
            val before = try {
                from.getTextBeforeCursor(READ_LENGTH, 0)?.toString()
            } catch (_: Exception) {
                null
            }
            handler.post {
                if (from === target && text.checked(before, READ_LENGTH, version)) onTextLoaded()
            }
        }
    }

    private inner class Tracked(private val raw: InputConnection) : InputConnectionWrapper(raw, false) {
        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? {
            if (flags != 0) return raw.getTextBeforeCursor(n, flags)
            text.before(n)?.let { return it }
            val length = maxOf(n, READ_LENGTH)
            val read = raw.getTextBeforeCursor(length, 0) ?: return null
            text.loaded(read, length, text.version)
            return read.takeLast(n)
        }

        override fun getSelectedText(flags: Int): CharSequence? =
            if (text.hasSelection() == false) null else raw.getSelectedText(flags)

        override fun commitText(added: CharSequence, newCursorPosition: Int): Boolean =
            raw.commitText(added, newCursorPosition).also {
                if (newCursorPosition == 1) text.commit(added) else text.forget()
                checkAfter(CHECK_DELAY_MS)
            }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
            raw.deleteSurroundingText(beforeLength, afterLength).also {
                text.deleteBefore(beforeLength)
                checkAfter(CHECK_DELAY_MS)
            }

        override fun setComposingText(added: CharSequence, newCursorPosition: Int): Boolean =
            raw.setComposingText(added, newCursorPosition).also {
                text.compose()
                checkAfter(CHECK_DELAY_MS)
            }

        override fun finishComposingText(): Boolean = raw.finishComposingText().also {
            text.finishComposing()
            checkAfter(CHECK_DELAY_MS)
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean = raw.sendKeyEvent(event).also { unknown() }

        override fun performEditorAction(editorAction: Int): Boolean =
            raw.performEditorAction(editorAction).also { unknown() }

        override fun performContextMenuAction(id: Int): Boolean =
            raw.performContextMenuAction(id).also { unknown() }

        override fun setSelection(start: Int, end: Int): Boolean = raw.setSelection(start, end).also { unknown() }

        private fun unknown() {
            text.forget()
            checkAfter(CHECK_DELAY_MS)
        }
    }

    private companion object {
        /** Characters read at once: more than any typing rule looks back. */
        const val READ_LENGTH = 256

        /** Typing has paused: check the copy against the app. */
        const val CHECK_DELAY_MS = 400L
    }
}
