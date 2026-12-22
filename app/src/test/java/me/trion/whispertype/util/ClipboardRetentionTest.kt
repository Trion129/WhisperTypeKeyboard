package me.trion.whispertype.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClipboardRetentionTest {
    @Test
    fun `until cleared keeps items forever`() {
        assertNull(clipboardMaxAgeMs(Prefs.CLIPBOARD_FOREVER, 7))
    }

    @Test
    fun `off keeps nothing`() {
        assertEquals(0L, clipboardMaxAgeMs(Prefs.CLIPBOARD_OFF, 7))
    }

    @Test
    fun `days are kept as chosen and clamped to 1 to 365`() {
        val day = 24L * 3_600_000L
        assertEquals(3 * day, clipboardMaxAgeMs(Prefs.CLIPBOARD_DAYS, 3))
        assertEquals(1 * day, clipboardMaxAgeMs(Prefs.CLIPBOARD_DAYS, 0))
        assertEquals(365 * day, clipboardMaxAgeMs(Prefs.CLIPBOARD_DAYS, 9999))
    }

    @Test
    fun `an unknown saved value keeps items until cleared`() {
        assertNull(clipboardMaxAgeMs("1h", 7))
    }
}
