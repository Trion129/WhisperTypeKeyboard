package me.trion.whispertype.ime

import org.junit.Assert.*
import org.junit.Test

class KeyPopupCatalogTest {

    @Test
    fun `letter a has the spec accents`() {
        assertEquals(
            listOf("à", "á", "â", "ä", "æ", "ã", "å", "ā"),
            KeyPopupCatalog.popupsFor("a")
        )
    }

    @Test
    fun `uppercase a uppercases accents except eszett`() {
        assertEquals(
            listOf("À", "Á", "Â", "Ä", "Æ", "Ã", "Å", "Ā"),
            KeyPopupCatalog.popupsFor("a", uppercase = true)
        )
        assertEquals(listOf("Ś", "Š", "ß"), KeyPopupCatalog.popupsFor("s", uppercase = true))
    }

    @Test
    fun `uppercase vowels uppercases their accents`() {
        assertEquals(
            listOf("È", "É", "Ê", "Ë", "Ē", "Ė", "Ę"),
            KeyPopupCatalog.popupsFor("e", uppercase = true)
        )
        assertEquals(
            listOf("Ì", "Í", "Î", "Ï", "Ī", "Į"),
            KeyPopupCatalog.popupsFor("i", uppercase = true)
        )
        assertEquals(
            listOf("Ò", "Ó", "Ô", "Ö", "Õ", "Ø", "Ō", "Œ"),
            KeyPopupCatalog.popupsFor("o", uppercase = true)
        )
        assertEquals(
            listOf("Ù", "Ú", "Û", "Ü", "Ū"),
            KeyPopupCatalog.popupsFor("u", uppercase = true)
        )
        assertEquals(listOf("Ÿ"), KeyPopupCatalog.popupsFor("y", uppercase = true))
    }

    @Test
    fun `uppercase accented consonants`() {
        assertEquals(listOf("Ç", "Ć", "Č"), KeyPopupCatalog.popupsFor("c", uppercase = true))
        assertEquals(listOf("Ñ", "Ń"), KeyPopupCatalog.popupsFor("n", uppercase = true))
        assertEquals(listOf("Ł"), KeyPopupCatalog.popupsFor("l", uppercase = true))
        assertEquals(listOf("Ź", "Ż", "Ž"), KeyPopupCatalog.popupsFor("z", uppercase = true))
    }

    @Test
    fun `uppercase base key maps the same as lowercase`() {
        assertEquals(
            KeyPopupCatalog.popupsFor("a", uppercase = true),
            KeyPopupCatalog.popupsFor("A", uppercase = true)
        )
    }

    @Test
    fun `symbols digits and space ignore uppercase`() {
        assertEquals(KeyPopupCatalog.popupsFor("$"), KeyPopupCatalog.popupsFor("$", uppercase = true))
        assertEquals(KeyPopupCatalog.popupsFor("1"), KeyPopupCatalog.popupsFor("1", uppercase = true))
        assertEquals(KeyPopupCatalog.popupsFor(" "), KeyPopupCatalog.popupsFor(" ", uppercase = true))
    }

    @Test
    fun `unknown key is empty`() {
        assertTrue(KeyPopupCatalog.popupsFor("q").isEmpty())
        assertTrue(KeyPopupCatalog.popupsFor("w", uppercase = true).isEmpty())
    }

    @Test
    fun `digit one has superscript and fractions`() {
        assertEquals(listOf("¹", "½", "⅓", "¼"), KeyPopupCatalog.popupsFor("1"))
    }

    @Test
    fun `currency and quotes match the spec`() {
        assertEquals(listOf("¢", "£", "€", "¥", "₹"), KeyPopupCatalog.popupsFor("$"))
        assertEquals(listOf("“", "”", "«", "»"), KeyPopupCatalog.popupsFor("\""))
        assertEquals(listOf("_", "–", "—", "•"), KeyPopupCatalog.popupsFor("-"))
        assertEquals(listOf("\\", "|", "÷"), KeyPopupCatalog.popupsFor("/"))
    }

    @Test
    fun `space has the seven frequent emoji`() {
        assertEquals(
            listOf("😊", "😂", "👍", "❤️", "🔥", "🎉", "🙏"),
            KeyPopupCatalog.popupsFor(" ")
        )
        assertEquals(KeyPopupCatalog.popupsFor(" "), KeyPopupCatalog.popupsFor("space"))
    }
}
