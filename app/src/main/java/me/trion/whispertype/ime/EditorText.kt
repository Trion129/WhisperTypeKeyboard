package me.trion.whispertype.ime

/**
 * The keyboard's own copy of the text before the cursor, so a key press does
 * not have to ask the app for it. Each ask blocks the keyboard until the app's
 * UI thread answers, which makes typing feel only as fast as that app.
 *
 * Every edit the keyboard sends is applied here too. The app reports where the
 * cursor ends up; a position no edit of ours explains means the user (or the
 * app) moved it, and the copy is dropped until the text is read again. An app
 * can also change or refuse text without moving the cursor, so the owner
 * re-reads it in the background after a pause ([checked]).
 *
 * Main thread only. Pure Kotlin (no Android types) so it can be unit tested.
 */
class EditorText {
    private val text = StringBuilder()

    /** [text] is what is before the cursor; otherwise nothing is known. */
    private var known = false

    /** [text] reaches back to the start of the field. */
    private var atStart = false

    /** Selection the app has, or will have once it applied our edits; -1 when unknown. */
    private var selStart = -1
    private var selEnd = -1

    /** Where our edits put the cursor, oldest first, until the app reports it. */
    private val expected = ArrayList<Int>()

    /** An unfinished phrase (live dictation) is in the text; the next edit may replace it. */
    private var composing = false

    /** The cursor moved and the owner put off its refresh until the text there is read ([checked]). */
    private var refreshOwed = false

    /** Changes with every edit, so a read that an edit overtook can be told apart. */
    var version = 0
        private set

    /** A field was opened; [before] is null when the app did not send its text along. */
    fun start(before: CharSequence?, requested: Int, start: Int, end: Int) {
        forget()
        composing = false
        refreshOwed = false
        setSelection(start, end)
        if (before != null) store(before, requested)
    }

    /** Something happened whose effect on the text cannot be predicted. */
    fun forget() {
        version++
        known = false
        text.setLength(0)
        selStart = -1
        selEnd = -1
        expected.clear()
    }

    fun commit(added: CharSequence) {
        if (endComposing()) return
        version++
        if (known) {
            text.append(added)
            if (text.length > MAX_LENGTH) {
                text.delete(0, text.length - KEEP_LENGTH)
                atStart = false
            }
        }
        // Typing replaces the selection.
        if (selStart >= 0) moveTo(selStart + added.length)
    }

    fun deleteBefore(count: Int) {
        if (endComposing()) return
        version++
        // At the start of the field there may be less to delete than asked.
        val deleted = if (known && atStart) minOf(count, text.length) else count
        if (known) {
            if (count > text.length && !atStart) known = false
            text.setLength(maxOf(0, text.length - count))
        }
        if (selStart >= 0) {
            val by = minOf(deleted, selStart)
            val length = selEnd - selStart
            if (length == 0) moveTo(selStart - by) else setSelection(selStart - by, selEnd - by)
        }
    }

    fun compose() {
        forget()
        composing = true
    }

    fun finishComposing() {
        endComposing()
    }

    /** The last [count] characters before the cursor, or null if the app has to be asked. */
    fun before(count: Int): String? {
        if (!known || (text.length < count && !atStart)) return null
        return text.substring(maxOf(0, text.length - count))
    }

    /** Whether text is selected, or null if the app has to be asked. */
    fun hasSelection(): Boolean? = if (selStart < 0) null else selStart != selEnd

    /**
     * Takes over the text read from the app, unless an edit overtook the read.
     * True if it differs from the copy (or there was none).
     */
    fun loaded(before: CharSequence, requested: Int, readVersion: Int): Boolean {
        if (readVersion != version) return false
        if (known) {
            val overlap = minOf(before.length, text.length)
            val same = before.takeLast(overlap).toString() == text.takeLast(overlap).toString() &&
                (before.length >= text.length || before.length >= requested) &&
                // Nothing can be before the start of the field: more text means a refused delete.
                !(atStart && before.length > text.length)
            if (same) {
                // Our edits have landed. A position the app never reported (it may skip
                // some) must not explain a later move by the user.
                expected.clear()
                store(before, requested)
                return false
            }
            // The app changed or refused an edit, so our idea of the cursor is off too.
            forget()
        }
        store(before, requested)
        return true
    }

    /**
     * The background read finished; [before] is null when the app did not answer.
     * True if the owner has to refresh what it shows: the text differs from the
     * copy, or the refresh was put off when the cursor moved. The latter counts
     * even if another read filled the copy in the meantime.
     */
    fun checked(before: CharSequence?, requested: Int, readVersion: Int): Boolean {
        // Overtaken by an edit or another move, which has its own check coming.
        if (readVersion != version) return false
        val changed = before != null && loaded(before, requested, readVersion)
        val refresh = changed || refreshOwed
        refreshOwed = false
        return refresh
    }

    /** The app reported its selection. False if our edits do not explain it: the text must be read again. */
    fun onSelection(start: Int, end: Int): Boolean {
        val explained = explains(start, end)
        if (!explained) {
            forget()
            setSelection(start, end)
        }
        refreshOwed = !explained
        return explained
    }

    private fun explains(start: Int, end: Int): Boolean {
        if (selStart >= 0 && !composing) {
            // The latest match: apps may report only the end of a burst of edits.
            val i = if (start == end) expected.lastIndexOf(start) else -1
            if (i >= 0) {
                expected.subList(0, i + 1).clear()
                return true
            }
            if (expected.isEmpty() && start == selStart && end == selEnd) return true
        }
        return false
    }

    private fun endComposing(): Boolean {
        if (!composing) return false
        composing = false
        forget()
        return true
    }

    private fun store(before: CharSequence, requested: Int) {
        known = true
        text.setLength(0)
        text.append(before)
        atStart = before.length < requested && selStart <= before.length
    }

    private fun moveTo(position: Int) {
        if (position == selStart && position == selEnd) return
        selStart = position
        selEnd = position
        expected += position
    }

    private fun setSelection(start: Int, end: Int) {
        if (start < 0 || end < 0) return
        selStart = minOf(start, end)
        selEnd = maxOf(start, end)
    }

    private companion object {
        const val MAX_LENGTH = 2048
        const val KEEP_LENGTH = 512
    }
}
