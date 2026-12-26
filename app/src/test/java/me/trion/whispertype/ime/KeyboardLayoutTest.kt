package me.trion.whispertype.ime

import org.junit.Assert.*
import org.junit.Test

class KeyboardLayoutTest {

    @Test
    fun `letters starts with qwerty not a digit row`() {
        val letters = KeyboardLayout.letters
        assertEquals(4, letters.size)
        assertEquals("q", letters[0].first().label)
        assertTrue(letters.none { row -> row.any { it.label == "1" } })
    }

    @Test
    fun `every mode bottom row has space and enter and no globe`() {
        val modes = listOf(
            KeyboardLayout.letters,
            KeyboardLayout.numbers,
            KeyboardLayout.symbols,
            KeyboardLayout.emoji
        )
        modes.forEach { rows ->
            val bottom = rows.last()
            assertTrue(bottom.none { it.label == "🌐" })
            assertTrue(bottom.any { it.type == KeyType.SPACE })
            assertTrue(bottom.any { it.type == KeyType.ENTER })
        }
    }

    @Test
    fun `letter e carries accent popups from the catalog`() {
        val e = KeyboardLayout.letters[0].first { it.label == "e" }
        assertEquals(KeyPopupCatalog.popupsFor("e"), e.popupLabels)
    }

    @Test
    fun `emoji search has popup free qwerty and local actions`() {
        val rows = KeyboardLayout.emojiSearch

        assertEquals(listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"), rows[0].map { it.label })
        assertEquals(listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"), rows[1].filter { it.type == KeyType.CHAR }.map { it.label })
        assertEquals(listOf("z", "x", "c", "v", "b", "n", "m"), rows[2].filter { it.type == KeyType.CHAR }.map { it.label })
        assertTrue(rows[2].any { it.type == KeyType.BACKSPACE })

        val bottom = rows.last()
        assertTrue(bottom.any { it.type == KeyType.SPACE })
        assertTrue(bottom.any { it.type == KeyType.MODE_EMOJI })
        assertTrue(bottom.any { it.type == KeyType.MODE_ABC })

        val queryKeys = rows.flatten().filter { it.type == KeyType.CHAR || it.type == KeyType.SPACE }
        assertTrue(queryKeys.isNotEmpty())
        assertTrue(queryKeys.all { it.popupLabels.isEmpty() })
    }

    @Test
    fun `numbers layer has the digit row`() {
        assertEquals(4, KeyboardLayout.numbers.size)
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"), KeyboardLayout.numbers[0].map { it.label })
        assertEquals(4, KeyboardLayout.symbols.size)
        assertEquals(4, KeyboardLayout.emoji.size)
    }

    @Test
    fun `symbols layer has angle brackets`() {
        val labels = KeyboardLayout.symbols.flatten().map { it.label }
        assertTrue("<" in labels)
        assertTrue(">" in labels)
    }

    @Test
    fun `parentheses long press to angle brackets`() {
        assertEquals("<", KeyPopupCatalog.popupsFor("(").first())
        assertEquals(">", KeyPopupCatalog.popupsFor(")").first())
    }

    @Test
    fun `every row adds up to the same width so keys line up`() {
        val all = listOf(
            KeyboardLayout.letters,
            KeyboardLayout.numbers,
            KeyboardLayout.symbols,
            KeyboardLayout.emojiSearch,
        ).flatten() + listOf(KeyboardLayout.emoji.last())
        all.forEach { row ->
            assertEquals(row.joinToString { it.label }, KeyboardLayout.ROW_WEIGHT, row.sumOf { it.weight.toDouble() }.toFloat(), 0.001f)
        }
    }

    @Test
    fun `split puts the gap in the middle of the qwerty row`() {
        val split = KeyboardMetrics.splitRow(KeyboardLayout.letters[0], 8f)
        val gapAt = split.indexOfFirst { it.type == KeyType.SPACER }
        assertEquals(listOf("q", "w", "e", "r", "t"), split.take(gapAt).map { it.label })
        assertEquals(listOf("y", "u", "i", "o", "p"), split.drop(gapAt + 1).map { it.label })
        assertEquals(8f, split[gapAt].weight, 0.001f)
    }

    @Test
    fun `split cuts the space bar into one per half`() {
        val split = KeyboardMetrics.splitRow(KeyboardLayout.letters.last(), 8f)
        val gapAt = split.indexOfFirst { it.type == KeyType.SPACER }
        assertEquals(KeyType.SPACE, split[gapAt - 1].type)
        assertEquals(KeyType.SPACE, split[gapAt + 1].type)
        val left = split.take(gapAt).sumOf { it.weight.toDouble() }
        val right = split.drop(gapAt + 1).sumOf { it.weight.toDouble() }
        assertEquals(left, right, 0.001)
    }

    @Test
    fun `split gap grows with the screen and never collapses`() {
        assertEquals(2f, KeyboardMetrics.splitGapWeight(300f), 0.001f)
        assertTrue(KeyboardMetrics.splitGapWeight(840f) > 8f)
    }
}
