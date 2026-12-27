package me.trion.whispertype.ime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationTargetTest {
    private val chat = "org.example.chat|42|null|1"

    @Test
    fun `words are typed into the field they were spoken for`() {
        val t = DictationTarget().apply { start(chat) }
        assertFalse(t.lost(chat))
    }

    @Test
    fun `another field never gets them`() {
        val t = DictationTarget().apply { start(chat) }
        assertTrue(t.lost("org.example.chat|7|null|1"))
        assertTrue(t.lost(null))
    }

    @Test
    fun `another chat whose box looks the same does not get them either`() {
        val t = DictationTarget().apply { start(chat) }
        t.leave()
        assertTrue(t.lost(chat))
    }

    @Test
    fun `leaving an earlier field does not affect the next dictation`() {
        val t = DictationTarget()
        t.leave()
        t.start(chat)
        assertFalse(t.lost(chat))
        t.leave()
        t.clear()
        assertFalse(t.lost(chat))
    }
}
