package me.trion.whispertype.ime

/**
 * The text field a dictation was started in, and whether its words may still
 * be typed there.
 *
 * The field's identity alone is not enough: two chats in one app usually have
 * message boxes that look exactly the same to a keyboard. So once the field
 * was left, the words are never typed, not even into a field that looks like
 * it: they could end up in a message to someone else.
 */
class DictationTarget {
    private var active = false
    private var field: String? = null
    private var left = false

    fun start(field: String?) {
        active = true
        left = false
        this.field = field
    }

    /** The field was left. Only hiding the keyboard does not count. */
    fun leave() {
        left = true
    }

    fun clear() {
        active = false
        field = null
    }

    /** Whether a dictation is waiting for its text but must not type it into [current]. */
    fun lost(current: String?): Boolean = active && (left || current != field)
}
