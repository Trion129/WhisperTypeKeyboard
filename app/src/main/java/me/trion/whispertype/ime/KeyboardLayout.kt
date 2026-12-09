package me.trion.whispertype.ime

enum class KeyType {
    CHAR,
    SHIFT,
    BACKSPACE,
    SPACE,
    ENTER,
    MODE_ABC,
    MODE_123,
    MODE_SYMBOLS,
    MODE_EMOJI,
    COMMA,
    PERIOD,
    /** Non-key filler used for iOS-style indents and the split-keyboard gap. */
    SPACER
}

data class KeyDef(
    val type: KeyType,
    val label: String = "",
    val shiftLabel: String = "",
    val code: Int = 0,
    val weight: Float = 1f,
    val icon: Boolean = false,
    val popupLabels: List<String> = emptyList()
)

object KeyboardLayout {
    enum class Mode { LETTERS, NUMBERS, SYMBOLS, EMOJI }

    const val ROW_WEIGHT = 10f

    private fun letter(c: String): KeyDef {
        return KeyDef(
            KeyType.CHAR,
            c,
            c.uppercase(),
            c[0].code,
            popupLabels = KeyPopupCatalog.popupsFor(c)
        )
    }

    private fun searchLetter(c: String): KeyDef = KeyDef(
        type = KeyType.CHAR,
        label = c,
        shiftLabel = c.uppercase(),
        code = c[0].code,
        popupLabels = emptyList(),
    )

    private fun symbol(c: String): KeyDef {
        return KeyDef(
            KeyType.CHAR,
            c,
            c,
            if (c.length == 1) c[0].code else 0,
            popupLabels = KeyPopupCatalog.popupsFor(c)
        )
    }

    // Every row adds up to ROW_WEIGHT so keys line up across rows like on iOS:
    // the a-row is indented half a key, shift/backspace are ~1.3 keys wide.
    private fun spacer(weight: Float) = KeyDef(KeyType.SPACER, weight = weight)

    // The mic is not a key: it sits bottom-right under the keys, as on iOS.
    private fun bottomRow(modeKey: KeyDef) = listOf(
        modeKey,
        KeyDef(KeyType.MODE_EMOJI, "emoji", weight = 1.25f, icon = true),
        KeyDef(KeyType.SPACE, "space", weight = 5.25f, popupLabels = KeyPopupCatalog.popupsFor(" ")),
        KeyDef(KeyType.ENTER, "return", weight = 2.25f)
    )

    private val bottomLetters = bottomRow(KeyDef(KeyType.MODE_123, "123", weight = 1.25f))
    private val bottomOther = bottomRow(KeyDef(KeyType.MODE_ABC, "ABC", weight = 1.25f))

    private val emojiSearchThird = listOf(
        spacer(1.5f),
        *listOf("z", "x", "c", "v", "b", "n", "m").map(::searchLetter).toTypedArray(),
        KeyDef(KeyType.BACKSPACE, "⌫", weight = 1.5f, icon = true),
    )

    private val bottomEmojiSearch = listOf(
        KeyDef(KeyType.MODE_ABC, "ABC", weight = 1.25f),
        KeyDef(KeyType.MODE_EMOJI, "emoji", weight = 1.25f, icon = true),
        KeyDef(KeyType.SPACE, "space", weight = 7.5f, popupLabels = emptyList()),
    )

    val letters: List<List<KeyDef>> = listOf(
        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").map { letter(it) },
        listOf(
            spacer(0.5f),
            *listOf("a", "s", "d", "f", "g", "h", "j", "k", "l").map { letter(it) }.toTypedArray(),
            spacer(0.5f)
        ),
        listOf(
            KeyDef(KeyType.SHIFT, "⇧", weight = 1.3f, icon = true),
            spacer(0.2f),
            *listOf("z", "x", "c", "v", "b", "n", "m").map { letter(it) }.toTypedArray(),
            spacer(0.2f),
            KeyDef(KeyType.BACKSPACE, "⌫", weight = 1.3f, icon = true)
        ),
        bottomLetters
    )

    val emojiSearch: List<List<KeyDef>> = listOf(
        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").map(::searchLetter),
        listOf(
            spacer(0.5f),
            *listOf("a", "s", "d", "f", "g", "h", "j", "k", "l").map(::searchLetter).toTypedArray(),
            spacer(0.5f)
        ),
        emojiSearchThird,
        bottomEmojiSearch,
    )

    /** iOS third row on the 123 / #+= layers: five wide punctuation keys. */
    private fun punctuationRow(switchKey: KeyDef) = listOf(
        switchKey,
        spacer(0.25f),
        *listOf(".", ",", "?", "!", "'").map { symbol(it).copy(weight = 1.4f) }.toTypedArray(),
        spacer(0.25f),
        KeyDef(KeyType.BACKSPACE, "⌫", weight = 1.25f, icon = true)
    )

    val numbers: List<List<KeyDef>> = listOf(
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { symbol(it) },
        listOf("-", "/", ":", ";", "(", ")", "$", "&", "@", "\"").map { symbol(it) },
        punctuationRow(KeyDef(KeyType.MODE_SYMBOLS, "#+=", weight = 1.25f)),
        bottomOther
    )

    val symbols: List<List<KeyDef>> = listOf(
        listOf("[", "]", "{", "}", "#", "%", "^", "*", "+", "=").map { symbol(it) },
        listOf("_", "\\", "|", "~", "<", ">", "€", "£", "¥", "•").map { symbol(it) },
        punctuationRow(KeyDef(KeyType.MODE_123, "123", weight = 1.25f)),
        bottomOther
    )

    val emoji: List<List<KeyDef>> = listOf(
        emptyList(),
        emptyList(),
        emptyList(),
        bottomOther
    )

    fun rowsFor(mode: Mode): List<List<KeyDef>> = when (mode) {
        Mode.LETTERS -> letters
        Mode.NUMBERS -> numbers
        Mode.SYMBOLS -> symbols
        Mode.EMOJI -> emoji
    }
}
