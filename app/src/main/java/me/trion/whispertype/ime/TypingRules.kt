package me.trion.whispertype.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo

/** RAW: a TYPE_NULL view (Moonlight stream, terminals) that takes key events and has no readable text. */
enum class FieldVariation { NORMAL, URI, EMAIL, PASSWORD, NUMBER, RAW }

enum class EnterAction { EDITOR_ACTION, NEW_LINE, KEY_EVENT }

object TypingRules {
    /**
     * Any password field, including numeric PINs (TYPE_NUMBER_VARIATION_PASSWORD).
     * Nothing typed in one may be learned, suggested or remembered.
     */
    fun isPasswordField(inputType: Int): Boolean {
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /** False for password fields and fields that ask for no suggestions (codes, usernames, ...). */
    fun suggestionsAllowed(inputType: Int): Boolean {
        if (isPasswordField(inputType)) return false
        val text = inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT
        return !(text && inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
    }

    fun fieldVariation(inputType: Int): FieldVariation {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        if (cls == InputType.TYPE_NULL) return FieldVariation.RAW
        if (cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE) {
            return FieldVariation.NUMBER
        }
        return when (inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_URI -> FieldVariation.URI
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> FieldVariation.EMAIL
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> FieldVariation.PASSWORD
            else -> FieldVariation.NORMAL
        }
    }

    fun shouldAutoPeriod(textBeforeCursor: String, variation: FieldVariation): Boolean {
        if (variation != FieldVariation.NORMAL) return false
        if (textBeforeCursor.isEmpty()) return false
        val last = textBeforeCursor.last()
        return last.isLetterOrDigit()
    }

    fun isApostrophe(c: Char): Boolean = c == '\'' || c == '\u2019'

    /**
     * The word being typed at the end of [before]: letters, plus apostrophes
     * inside it ("don'", "don't"), without leading quotes.
     */
    fun currentWord(before: String): String {
        var start = before.length
        while (start > 0) {
            val c = before[start - 1]
            if (c.isLetter() || isApostrophe(c)) start-- else break
        }
        var word = before.substring(start)
        while (word.isNotEmpty() && isApostrophe(word[0])) word = word.substring(1)
        return word
    }

    /**
     * The word a space or punctuation ends, for learning: [currentWord] without
     * a trailing apostrophe ("dogs'" gives "dogs"). Never the part of a
     * contraction before its apostrophe.
     */
    fun wordToLearn(before: String): String =
        currentWord(before).trimEnd { isApostrophe(it) }

    /**
     * Whether the text ends in a lone lowercase "i" (only whitespace, or
     * nothing, before it), which becomes "I" when a space is typed after it.
     * Ordinary text fields only: not web addresses, email or passwords.
     * Only while auto capitalization is on: with it off the user decides
     * casing, and "i" is a word of its own in Catalan and Italian.
     */
    fun shouldCapitalizeLoneI(
        textBeforeCursor: String,
        variation: FieldVariation,
        autoCaps: Boolean,
    ): Boolean {
        if (!autoCaps) return false
        if (variation != FieldVariation.NORMAL || !textBeforeCursor.endsWith("i")) return false
        return textBeforeCursor.length == 1 || textBeforeCursor[textBeforeCursor.length - 2].isWhitespace()
    }

    /**
     * Whether a swiped word typed after [previous] needs a space before it:
     * not at the start of a line or after a space, nor right after an
     * opening bracket or quote, or a character that joins words (@ # / - _).
     */
    fun needsSpaceBeforeWord(previous: Char): Boolean =
        !previous.isWhitespace() && previous !in "([{\"'“‘@#/-_"

    /**
     * A second space should become ". " only right after the first one: the
     * text must end in exactly one space preceded by a letter or digit.
     * Checking only the time since the last space turned fast typing like
     * "to be" (space, t, o, space within 500 ms) into "t. Be".
     */
    fun shouldDoubleSpacePeriod(textBeforeCursor: String, variation: FieldVariation): Boolean {
        if (!textBeforeCursor.endsWith(' ') || textBeforeCursor.endsWith("  ")) return false
        return shouldAutoPeriod(textBeforeCursor.dropLast(1), variation)
    }

    fun shouldSentenceCap(textBeforeCursor: String, variation: FieldVariation): Boolean {
        if (variation != FieldVariation.NORMAL) return false
        val trimmed = textBeforeCursor.trimEnd()
        if (trimmed.isEmpty()) return true
        return trimmed.last() in ".?!"
    }

    /**
     * Auto capitalization for dictation. Models capitalize the first word of
     * every transcript (or of none), so make it follow the text before the
     * cursor: a capital when a new sentence starts, lowercase mid-sentence.
     * Words that look deliberate ("I", "I'm", "OK", "iPhone") stay as they are.
     */
    fun matchDictationCase(transcript: String, textBeforeCursor: String, variation: FieldVariation): String {
        if (variation != FieldVariation.NORMAL) return transcript
        val firstWord = transcript.takeWhile { !it.isWhitespace() }
        if (firstWord.isEmpty() || firstWord.drop(1).any { it.isUpperCase() }) return transcript
        val sentenceStart = textBeforeCursor.trimEnd(' ', '\t').endsWith('\n') ||
            shouldSentenceCap(textBeforeCursor, variation)
        if (sentenceStart) return transcript.replaceFirstChar { it.uppercaseChar() }
        if (firstWord.length < 2 || !firstWord[0].isUpperCase()) return transcript
        if (firstWord[0] == 'I' && !firstWord[1].isLetter()) return transcript
        return transcript.replaceFirstChar { it.lowercaseChar() }
    }

    fun enterAction(imeOptions: Int, inputType: Int, preferNewLine: Boolean): EnterAction {
        val multiLine = inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
        if (preferNewLine && multiLine) return EnterAction.NEW_LINE
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED &&
            imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0
        ) {
            return EnterAction.EDITOR_ACTION
        }
        return EnterAction.KEY_EVENT
    }

    fun previousWordLength(textBeforeCursor: String): Int {
        if (textBeforeCursor.isEmpty()) return 0
        var i = textBeforeCursor.length
        while (i > 0 && textBeforeCursor[i - 1].isWhitespace()) i--
        val wordEnd = i
        while (i > 0 && !textBeforeCursor[i - 1].isWhitespace()) i--
        return textBeforeCursor.length - i
    }

    fun previousGraphemeLength(text: String): Int {
        if (text.isEmpty()) return 0
        var i = text.length
        fun prev(): Int = Character.codePointBefore(text, i)
        fun back() {
            i = Character.offsetByCodePoints(text, i, -1)
        }

        back()
        val last = Character.codePointAt(text, i)
        if (isClusterExtender(last) || last == KEYCAP) {
            while (i > 0 && isClusterExtender(prev())) back()
            if (i > 0) back()
        }
        while (i > 0 && prev() == ZWJ) {
            back()
            if (i == 0) break
            back()
            while (i > 0 && isClusterExtender(prev())) back()
        }
        if (i > 0 && isRegionalIndicator(Character.codePointAt(text, i)) && isRegionalIndicator(prev())) {
            back()
        }
        return text.length - i
    }

    private fun isClusterExtender(cp: Int): Boolean {
        return cp == 0xFE0E ||
            cp == 0xFE0F ||
            cp == KEYCAP ||
            cp in 0xFE00..0xFE0D ||
            cp in 0x1F3FB..0x1F3FF ||
            cp in 0xE0020..0xE007F ||
            Character.getType(cp) == Character.NON_SPACING_MARK.toInt() ||
            Character.getType(cp) == Character.ENCLOSING_MARK.toInt() ||
            Character.getType(cp) == Character.COMBINING_SPACING_MARK.toInt()
    }

    private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

    private const val ZWJ = 0x200D
    private const val KEYCAP = 0x20E3
}
