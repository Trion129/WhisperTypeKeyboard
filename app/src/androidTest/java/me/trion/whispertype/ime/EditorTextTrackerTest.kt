package me.trion.whispertype.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** Which reads [EditorTextTracker] answers itself, against a fake app. */
@RunWith(AndroidJUnit4::class)
class EditorTextTrackerTest {
    /** An app's text field; once [closed] it answers nothing and drops what is typed. */
    private class FakeField(var text: String) : InputConnectionWrapper(null, true) {
        var closed = false
        var reads = 0

        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? {
            reads++
            return if (closed) null else text.takeLast(n)
        }

        override fun commitText(added: CharSequence, newCursorPosition: Int): Boolean {
            if (!closed) text += added
            return !closed
        }
    }

    private val info = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT
        initialSelStart = 5
        initialSelEnd = 5
    }

    private fun EditorTextTracker.read(field: InputConnection) =
        connection(field)!!.getTextBeforeCursor(64, 0)?.toString()

    /** Runs [block] on the main thread in one go, so no background check comes in between. */
    private fun withTracker(block: EditorTextTracker.(FakeField) -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val field = FakeField("Hello")
            val tracker = EditorTextTracker {}
            tracker.onStartInput(info, field)
            tracker.onKeyboardShown()
            assertEquals("Hello", tracker.read(field))
            try {
                tracker.block(field)
            } finally {
                tracker.destroy()
            }
        }
    }

    @Test
    fun readsAreAnsweredFromTheCopyWhileTyping() = withTracker { field ->
        val before = field.reads
        connection(field)!!.commitText("!", 1)
        assertEquals("Hello!", read(field))
        assertEquals(before, field.reads)
    }

    @Test
    fun aFieldThatClosedWhileTheKeyboardWasHiddenIsNoticed() = withTracker { field ->
        onKeyboardHidden()
        field.closed = true
        assertNull("The copy answered for a closed field", read(field))
    }

    @Test
    fun textTypedWhileHiddenIsKnownWhenShownAgain() = withTracker { field ->
        onKeyboardHidden()
        connection(field)!!.commitText(" there", 1)
        onKeyboardShown()
        assertEquals("Hello there", read(field))
    }
}
