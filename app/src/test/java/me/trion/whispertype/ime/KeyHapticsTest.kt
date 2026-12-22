package me.trion.whispertype.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyHapticsTest {
    @Test
    fun `new installs start at Medium`() {
        assertEquals(KeyHaptics.MEDIUM, KeyHaptics.initialLevel(freshInstall = true))
    }

    @Test
    fun `users who update keep the original vibration`() {
        assertEquals(KeyHaptics.ORIGINAL, KeyHaptics.initialLevel(freshInstall = false))
    }
}
