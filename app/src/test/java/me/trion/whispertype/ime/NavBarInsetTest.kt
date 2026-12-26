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

    @Test
    fun `gesture navigation lets the keyboard's own bottom row sit in the gesture area`() {
        assertEquals(0, NavBarInset.clearInset(barInsetPx = 88, tappableInsetPx = 0, ownBottomRow = true))
    }

    @Test
    fun `three-button navigation keeps the full inset`() {
        assertEquals(126, NavBarInset.clearInset(barInsetPx = 126, tappableInsetPx = 126, ownBottomRow = true))
    }

    @Test
    fun `the system IME strip keeps the full inset`() {
        assertEquals(88, NavBarInset.clearInset(barInsetPx = 88, tappableInsetPx = 0, ownBottomRow = false))
    }

    @Test
    fun `placeholder zero insets on 3-button navigation still keep the previous inset`() {
        val nav = NavBarInset.clearInset(barInsetPx = 0, tappableInsetPx = 0, ownBottomRow = true)
        assertEquals(126, NavBarInset.resolveBottomInset(nav, nav, navigationBarVisible = true, previousInsetPx = 126))
    }
}
