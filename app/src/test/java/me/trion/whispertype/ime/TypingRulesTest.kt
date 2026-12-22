package me.trion.whispertype.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.*
import org.junit.Test

class TypingRulesTest {

    @Test
    fun `auto period after letter in normal field`() {
        assertTrue(TypingRules.shouldAutoPeriod("hello", FieldVariation.NORMAL))
        assertTrue(TypingRules.shouldAutoPeriod("ok2", FieldVariation.NORMAL))
    }

    @Test
    fun `auto period off for empty or non letter`() {
        assertFalse(TypingRules.shouldAutoPeriod("", FieldVariation.NORMAL))
        assertFalse(TypingRules.shouldAutoPeriod("hello ", FieldVariation.NORMAL))
        assertFalse(TypingRules.shouldAutoPeriod("hello.", FieldVariation.NORMAL))
    }

    @Test
    fun `auto period off in uri email password number`() {
        assertFalse(TypingRules.shouldAutoPeriod("hello", FieldVariation.URI))
        assertFalse(TypingRules.shouldAutoPeriod("hello", FieldVariation.EMAIL))
        assertFalse(TypingRules.shouldAutoPeriod("hello", FieldVariation.PASSWORD))
        assertFalse(TypingRules.shouldAutoPeriod("hello", FieldVariation.NUMBER))
    }

    @Test
    fun `no auto caps or period in TYPE_NULL views like Moonlight`() {
        val raw = TypingRules.fieldVariation(InputType.TYPE_NULL)
        assertEquals(FieldVariation.RAW, raw)
        // A TYPE_NULL view never returns text before the cursor.
        assertFalse(TypingRules.shouldSentenceCap("", raw))
        assertFalse(TypingRules.shouldAutoPeriod("hello", raw))
        assertEquals("hello", TypingRules.matchDictationCase("hello", "", raw))
    }

    @Test
    fun `field variation from input type`() {
        assertEquals(FieldVariation.NORMAL, TypingRules.fieldVariation(InputType.TYPE_CLASS_TEXT))
        assertEquals(FieldVariation.NUMBER, TypingRules.fieldVariation(InputType.TYPE_CLASS_NUMBER))
        assertEquals(
            FieldVariation.PASSWORD,
            TypingRules.fieldVariation(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
        )
    }

    @Test
    fun `sentence cap at start or after terminator`() {
        assertTrue(TypingRules.shouldSentenceCap("", FieldVariation.NORMAL))
        assertTrue(TypingRules.shouldSentenceCap("   ", FieldVariation.NORMAL))
        assertTrue(TypingRules.shouldSentenceCap("Hi.", FieldVariation.NORMAL))
        assertTrue(TypingRules.shouldSentenceCap("Hi. ", FieldVariation.NORMAL))
        assertTrue(TypingRules.shouldSentenceCap("Go?", FieldVariation.NORMAL))
        assertTrue(TypingRules.shouldSentenceCap("Wow!", FieldVariation.NORMAL))
        assertFalse(TypingRules.shouldSentenceCap("Hi", FieldVariation.NORMAL))
        assertFalse(TypingRules.shouldSentenceCap("Hi.", FieldVariation.PASSWORD))
    }

    @Test
    fun `dictation mid sentence lowercases the first word`() {
        val n = FieldVariation.NORMAL
        assertEquals("then we left", TypingRules.matchDictationCase("Then we left", "I went home ", n))
        assertEquals("then we left", TypingRules.matchDictationCase("Then we left", "I went home,", n))
        assertEquals("über alles", TypingRules.matchDictationCase("Über alles", "Deutschland ", n))
    }

    @Test
    fun `dictation keeps capital at sentence start`() {
        val n = FieldVariation.NORMAL
        assertEquals("Then we left", TypingRules.matchDictationCase("Then we left", "", n))
        assertEquals("Then we left", TypingRules.matchDictationCase("Then we left", "Done. ", n))
        assertEquals("Then we left", TypingRules.matchDictationCase("Then we left", "Done?", n))
        assertEquals("Then we left", TypingRules.matchDictationCase("Then we left", "list\n", n))
        assertEquals("Then we left", TypingRules.matchDictationCase("Then we left", "list\n ", n))
    }

    @Test
    fun `dictation gets a capital at sentence start when the model gave none`() {
        val n = FieldVariation.NORMAL
        assertEquals("It was fun", TypingRules.matchDictationCase("it was fun", "I went home. ", n))
        assertEquals("École", TypingRules.matchDictationCase("école", "", n))
        assertEquals("A dog ran", TypingRules.matchDictationCase("a dog ran", "list\n", n))
        assertEquals("iPhone works", TypingRules.matchDictationCase("iPhone works", "", n))
        assertEquals("नमस्ते", TypingRules.matchDictationCase("नमस्ते", "", n))
        assertEquals("park today", TypingRules.matchDictationCase("park today", "I went to the ", n))
        assertEquals("in time", TypingRules.matchDictationCase("in time", "", FieldVariation.EMAIL))
    }

    @Test
    fun `dictation keeps deliberate capitals`() {
        val n = FieldVariation.NORMAL
        assertEquals("I think so", TypingRules.matchDictationCase("I think so", "and ", n))
        assertEquals("I'm here", TypingRules.matchDictationCase("I'm here", "and ", n))
        assertEquals("OK then", TypingRules.matchDictationCase("OK then", "and ", n))
        assertEquals("McDonald's", TypingRules.matchDictationCase("McDonald's", "at ", n))
        assertEquals("In time", TypingRules.matchDictationCase("In time", "x", FieldVariation.EMAIL))
        assertEquals("in time", TypingRules.matchDictationCase("In time", "just ", n))
        assertEquals("नमस्ते", TypingRules.matchDictationCase("नमस्ते", "और ", n))
    }

    @Test
    fun `enter sends by default and adds a new line when preferred`() {
        val send = EditorInfo.IME_ACTION_SEND
        val multi = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        val single = InputType.TYPE_CLASS_TEXT
        assertEquals(EnterAction.EDITOR_ACTION, TypingRules.enterAction(send, multi, false))
        assertEquals(EnterAction.NEW_LINE, TypingRules.enterAction(send, multi, true))
        // Single-line fields (search, URL) cannot hold a new line, so keep the action.
        assertEquals(EnterAction.EDITOR_ACTION, TypingRules.enterAction(send, single, true))
        assertEquals(
            EnterAction.KEY_EVENT,
            TypingRules.enterAction(send or EditorInfo.IME_FLAG_NO_ENTER_ACTION, multi, false),
        )
        assertEquals(EnterAction.KEY_EVENT, TypingRules.enterAction(EditorInfo.IME_ACTION_NONE, single, false))
    }

    @Test
    fun `previous word length includes trailing whitespace`() {
        assertEquals(5, TypingRules.previousWordLength("hello world"))
        assertEquals(6, TypingRules.previousWordLength("hello "))
        assertEquals(5, TypingRules.previousWordLength("hello"))
        assertEquals(0, TypingRules.previousWordLength(""))
        assertEquals(1, TypingRules.previousWordLength(" "))
    }

    @Test
    fun `ascii letter deletes one unit`() {
        assertEquals(1, TypingRules.previousGraphemeLength("hello"))
        assertEquals(0, TypingRules.previousGraphemeLength(""))
    }

    @Test
    fun `emoji surrogate pair deletes as one grapheme`() {
        assertEquals(2, TypingRules.previousGraphemeLength("😀"))
        assertEquals(2, TypingRules.previousGraphemeLength("a😀"))
    }

    @Test
    fun `skin tone and zwj sequences delete as one grapheme`() {
        assertEquals("👋🏻".length, TypingRules.previousGraphemeLength("👋🏻"))
        assertEquals("👨‍👩‍👧".length, TypingRules.previousGraphemeLength("hi👨‍👩‍👧"))
    }

    @Test
    fun `flag and keycap sequences delete as one grapheme`() {
        assertEquals("🇺🇸".length, TypingRules.previousGraphemeLength("🇺🇸"))
        assertEquals("2️⃣".length, TypingRules.previousGraphemeLength("2️⃣"))
    }

    @Test
    fun `combining accent deletes with its base`() {
        assertEquals(2, TypingRules.previousGraphemeLength("e\u0301"))
        assertEquals(1, TypingRules.previousGraphemeLength("é"))
    }

    @Test
    fun `a swiped word gets a space after words and punctuation`() {
        assertTrue(TypingRules.needsSpaceBeforeWord('o'))
        assertTrue(TypingRules.needsSpaceBeforeWord('.'))
        assertTrue(TypingRules.needsSpaceBeforeWord(','))
    }

    @Test
    fun `a swiped word gets no space after a space, line break, bracket or quote`() {
        for (c in listOf(' ', '\n', '(', '"', '\'', '“', '@', '#', '/', '-')) {
            assertFalse("after '$c'", TypingRules.needsSpaceBeforeWord(c))
        }
    }

    @Test
    fun `a lone i is capitalized`() {
        assertTrue(TypingRules.shouldCapitalizeLoneI("i", FieldVariation.NORMAL, autoCaps = true))
        assertTrue(TypingRules.shouldCapitalizeLoneI("so i", FieldVariation.NORMAL, autoCaps = true))
        assertTrue(TypingRules.shouldCapitalizeLoneI("hello\ni", FieldVariation.NORMAL, autoCaps = true))
    }

    @Test
    fun `i inside a word, after punctuation, or in a non-text field is left alone`() {
        assertFalse(TypingRules.shouldCapitalizeLoneI("hi", FieldVariation.NORMAL, autoCaps = true))
        assertFalse(TypingRules.shouldCapitalizeLoneI("(i", FieldVariation.NORMAL, autoCaps = true))
        assertFalse(TypingRules.shouldCapitalizeLoneI("I", FieldVariation.NORMAL, autoCaps = true))
        assertFalse(TypingRules.shouldCapitalizeLoneI("", FieldVariation.NORMAL, autoCaps = true))
        assertFalse(TypingRules.shouldCapitalizeLoneI("i", FieldVariation.URI, autoCaps = true))
        assertFalse(TypingRules.shouldCapitalizeLoneI("i", FieldVariation.EMAIL, autoCaps = true))
        assertFalse(TypingRules.shouldCapitalizeLoneI("i", FieldVariation.PASSWORD, autoCaps = true))
    }

    @Test
    fun `a lone i is left alone when auto capitalization is off`() {
        assertFalse(TypingRules.shouldCapitalizeLoneI("i", FieldVariation.NORMAL, autoCaps = false))
        assertFalse(TypingRules.shouldCapitalizeLoneI("so i", FieldVariation.NORMAL, autoCaps = false))
    }

    @Test
    fun `the current word includes inner apostrophes but not leading quotes`() {
        assertEquals("don't", TypingRules.currentWord("I don't"))
        assertEquals("doesn\u2019t", TypingRules.currentWord("it doesn\u2019t"))
        assertEquals("don'", TypingRules.currentWord("I don'"))
        assertEquals("hello", TypingRules.currentWord("say 'hello"))
        assertEquals("wor", TypingRules.currentWord("hello wor"))
        assertEquals("", TypingRules.currentWord("hello "))
        assertEquals("", TypingRules.currentWord(""))
    }

    @Test
    fun `a contraction is never learned as the part before its apostrophe`() {
        assertEquals("don't", TypingRules.wordToLearn("I don't"))
        assertEquals("can\u2019t", TypingRules.wordToLearn("I can\u2019t"))
        assertEquals("dogs", TypingRules.wordToLearn("the dogs'"))
        assertEquals("don", TypingRules.wordToLearn("don"))
    }

    @Test
    fun `double space period needs the space right before the cursor`() {
        assertTrue(TypingRules.shouldDoubleSpacePeriod("hello ", FieldVariation.NORMAL))
        assertTrue(TypingRules.shouldDoubleSpacePeriod("ok2 ", FieldVariation.NORMAL))
        // Fast typing: a short word between two spaces must not be eaten.
        assertFalse(TypingRules.shouldDoubleSpacePeriod("typing to", FieldVariation.NORMAL))
        assertFalse(TypingRules.shouldDoubleSpacePeriod("hello  ", FieldVariation.NORMAL))
        assertFalse(TypingRules.shouldDoubleSpacePeriod("hello. ", FieldVariation.NORMAL))
        assertFalse(TypingRules.shouldDoubleSpacePeriod(" ", FieldVariation.NORMAL))
        assertFalse(TypingRules.shouldDoubleSpacePeriod("hello ", FieldVariation.PASSWORD))
    }

    @Test
    fun `every password variation is a password field`() {
        val text = android.text.InputType.TYPE_CLASS_TEXT
        val number = android.text.InputType.TYPE_CLASS_NUMBER
        listOf(
            text or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
            text or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            text or android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            number or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        ).forEach {
            assertTrue(TypingRules.isPasswordField(it))
            assertFalse(TypingRules.suggestionsAllowed(it))
        }
        assertFalse(TypingRules.isPasswordField(text))
        assertFalse(TypingRules.isPasswordField(number))
        assertFalse(TypingRules.isPasswordField(text or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
    }

    @Test
    fun `no suggestions flag turns suggestions off`() {
        val text = android.text.InputType.TYPE_CLASS_TEXT
        assertTrue(TypingRules.suggestionsAllowed(text))
        assertFalse(TypingRules.suggestionsAllowed(text or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        assertTrue(TypingRules.suggestionsAllowed(android.text.InputType.TYPE_CLASS_PHONE))
    }
}
