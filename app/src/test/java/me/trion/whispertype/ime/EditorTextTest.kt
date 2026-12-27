package me.trion.whispertype.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorTextTest {
    private fun opened(before: String, start: Int = before.length, end: Int = start) =
        EditorText().apply { start(before, 256, start, end) }

    @Test
    fun typingIsAnsweredWithoutAskingTheApp() {
        val t = opened("Hello")
        t.commit(" ")
        t.commit("w")
        assertEquals("Hello w", t.before(64))
        assertEquals(" w", t.before(2))
        t.deleteBefore(2)
        assertEquals("Hello", t.before(64))
        assertEquals(false, t.hasSelection())
    }

    @Test
    fun reportsOfOurOwnEditsKeepTheCopy() {
        val t = opened("")
        "abc".forEach { t.commit(it.toString()) }
        assertTrue(t.onSelection(1, 1))
        assertTrue(t.onSelection(3, 3)) // the app skipped 2
        assertTrue(t.onSelection(3, 3))
        assertEquals("abc", t.before(64))
    }

    @Test
    fun aMovedCursorDropsTheCopy() {
        val t = opened("Hello world")
        assertFalse(t.onSelection(5, 5))
        assertNull(t.before(1))
        assertTrue(t.loaded("Hello", 256, t.version))
        assertEquals("Hello", t.before(64))
        // Back in step: the next key is explained again.
        t.commit("s")
        assertTrue(t.onSelection(6, 6))
        assertEquals("Hellos", t.before(64))
    }

    @Test
    fun aSentMessageThatClearsTheFieldIsNoticed() {
        val t = opened("")
        t.commit("h")
        t.commit("i")
        assertTrue(t.onSelection(2, 2))
        assertFalse(t.onSelection(0, 0))
        assertNull(t.before(64))
    }

    @Test
    fun aRefusedLetterIsCorrectedByTheCheck() {
        // A digits-only field: no cursor report ever comes for the "x".
        val t = opened("12")
        t.commit("x")
        assertEquals("12x", t.before(64))
        assertTrue(t.loaded("12", 256, t.version))
        assertEquals("12", t.before(64))
        assertNull("the cursor is not trusted either", t.hasSelection())
    }

    @Test
    fun aCheckThatAgreesChangesNothing() {
        val t = opened("")
        t.commit("ok")
        assertFalse(t.loaded("ok", 256, t.version))
        assertTrue(t.onSelection(2, 2))
        assertEquals("ok", t.before(64))
    }

    @Test
    fun aReadOvertakenByAKeyIsIgnored() {
        val t = opened("a")
        val version = t.version
        t.commit("b")
        assertFalse(t.loaded("a", 256, version))
        assertEquals("ab", t.before(64))
    }

    @Test
    fun aSelectionIsReplacedByTyping() {
        val t = opened("Hello ", start = 6, end = 11)
        assertEquals(true, t.hasSelection())
        t.commit("y")
        assertEquals(false, t.hasSelection())
        assertEquals("Hello y", t.before(64))
        assertTrue(t.onSelection(7, 7))
    }

    @Test
    fun deletingBeyondTheKnownTextAsksTheApp() {
        val t = EditorText()
        t.start("x".repeat(256), 256, 1000, 1000)
        assertNull("only 256 characters are known", t.before(300))
        t.deleteBefore(300)
        assertNull(t.before(1))
        assertTrue(t.onSelection(700, 700))
    }

    @Test
    fun deletingAtTheStartOfTheFieldChangesNothing() {
        val t = opened("")
        t.deleteBefore(1)
        assertEquals("", t.before(64))
        assertTrue(t.onSelection(0, 0))
    }

    @Test
    fun partOfALongFieldIsNotTakenForItsStart() {
        // The app returned less than asked although the cursor is far from the start.
        val t = opened("tail", start = 5000)
        assertEquals("tail", t.before(4))
        assertNull(t.before(64))
    }

    @Test
    fun anUnfinishedPhraseIsNeverGuessedAt() {
        val t = opened("Say")
        t.compose()
        assertNull(t.before(1))
        t.commit(" hello")
        assertNull("the commit replaced the phrase", t.before(1))
        assertTrue(t.loaded("Say hello", 256, t.version))
        t.commit("!")
        assertEquals("Say hello!", t.before(64))
    }

    @Test
    fun longTypingKeepsABoundedCopy() {
        val t = opened("")
        repeat(5000) { t.commit("a") }
        assertEquals(64, t.before(64)!!.length)
        assertNull(t.before(4000))
        assertTrue(t.onSelection(5000, 5000))
    }

    @Test
    fun aTapIsNotTakenForAnEditTheAppNeverReported() {
        // Swapping "form" for "from" leaves the cursor where it was, so the app reports nothing.
        val t = opened("I go form")
        t.deleteBefore(4)
        t.commit("from")
        assertFalse(t.checked("I go from", 256, t.version))
        assertFalse("the user tapped before \"from\"", t.onSelection(5, 5))
        assertNull(t.before(64))
    }

    @Test
    fun aRefusedDeleteIsNoticedWhenNothingIsLeft() {
        // The app puts the "@" back without moving the cursor.
        val t = opened("@")
        t.deleteBefore(1)
        assertEquals("", t.before(64))
        assertTrue(t.checked("@", 256, t.version))
        assertEquals("@", t.before(64))
        assertNull("the cursor is not trusted either", t.hasSelection())
    }

    @Test
    fun aRefusedDeleteOfARepeatedLetterIsNoticed() {
        val t = opened("aa")
        t.deleteBefore(1)
        assertTrue(t.checked("aa", 256, t.version))
        assertEquals("aa", t.before(64))
    }

    @Test
    fun moreTextBeforeAPartialCopyIsNotADifference() {
        val t = opened("tail", start = 5000)
        assertFalse(t.checked("long tail", 256, t.version))
        assertEquals("long tail", t.before(9))
    }

    @Test
    fun aMoveIsRefreshedEvenIfAnotherReadCameFirst() {
        val t = opened("Hello world")
        assertFalse(t.onSelection(5, 5))
        t.loaded("Hello", 256, t.version) // a key needed the text before the check was done
        assertTrue(t.checked("Hello", 256, t.version))
        assertFalse("only once", t.checked("Hello", 256, t.version))
    }

    @Test
    fun aMoveIsRefreshedEvenIfTheAppDoesNotAnswer() {
        val t = opened("Hello world")
        assertFalse(t.onSelection(5, 5))
        assertTrue(t.checked(null, 256, t.version))
        assertFalse("nothing is waiting", t.checked(null, 256, t.version))
    }

    @Test
    fun anOvertakenCheckLeavesTheRefreshToTheNextOne() {
        val t = opened("Hello world")
        assertFalse(t.onSelection(5, 5))
        val version = t.version
        t.commit("s")
        assertFalse(t.checked("Hello", 256, version))
        assertTrue(t.checked("Hellos", 256, t.version))
    }
}
