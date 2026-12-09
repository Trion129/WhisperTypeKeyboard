package me.trion.whispertype.ime

import org.junit.Assert.*
import org.junit.Test

class NavBarInsetTest {

    @Test
    fun `zero system inset keeps the layout padding`() {
        assertEquals(6, NavBarInset.bottomPadding(basePaddingPx = 6, systemInsetPx = 0))
    }

    @Test
    fun `gesture bar inset is added on top of the layout padding`() {
        assertEquals(54, NavBarInset.bottomPadding(basePaddingPx = 6, systemInsetPx = 48))
    }

    @Test
    fun `negative or missing inset is treated as zero`() {
        assertEquals(6, NavBarInset.bottomPadding(basePaddingPx = 6, systemInsetPx = -12))
    }
    @Test
    fun `larger gesture inset wins`() {
        assertEquals(126, NavBarInset.effectiveBottomInset(63, 126))
    }

    @Test
    fun `larger navigation inset wins`() {
        assertEquals(126, NavBarInset.effectiveBottomInset(126, 63))
    }

    @Test
    fun `zero insets keep zero`() {
        assertEquals(0, NavBarInset.effectiveBottomInset(0, 0))
    }

    @Test
    fun `negative insets are treated as zero`() {
        assertEquals(0, NavBarInset.effectiveBottomInset(-12, -4))
    }

    @Test
    fun placeholderZeroWhileNavBarVisibleKeepsThePreviousInset() {
        assertEquals(84, NavBarInset.resolveBottomInset(0, 0, navigationBarVisible = true, previousInsetPx = 84))
    }

    @Test
    fun realInsetsReplaceThePreviousOne() {
        assertEquals(84, NavBarInset.resolveBottomInset(63, 84, navigationBarVisible = true, previousInsetPx = 0))
        assertEquals(126, NavBarInset.resolveBottomInset(126, 0, navigationBarVisible = true, previousInsetPx = 84))
    }

    @Test
    fun hiddenNavBarStillDropsToZero() {
        assertEquals(0, NavBarInset.resolveBottomInset(0, 0, navigationBarVisible = false, previousInsetPx = 84))
    }
}
