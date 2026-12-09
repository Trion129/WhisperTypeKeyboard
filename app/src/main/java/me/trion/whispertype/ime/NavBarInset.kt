package me.trion.whispertype.ime

/**
 * Extra bottom padding so the IME clears a gesture / 3-button nav bar
 * only when the system actually reports one. Phones whose IME window
 * already sits above the bar send 0 and keep the layout's own padding.
 */
object NavBarInset {
    fun effectiveBottomInset(
        navigationBarInsetPx: Int,
        systemGestureInsetPx: Int,
    ): Int {
        return maxOf(navigationBarInsetPx, systemGestureInsetPx, 0)
    }
    /**
     * Android first dispatches all-zero insets while still reporting the nav
     * bar as visible, then the real values ~10 ms later. Applying that zero
     * makes the keyboard jump, so keep [previousInsetPx] for it. A hidden nav
     * bar (full-screen apps) still yields 0.
     */
    fun resolveBottomInset(
        navigationBarInsetPx: Int,
        systemGestureInsetPx: Int,
        navigationBarVisible: Boolean,
        previousInsetPx: Int,
    ): Int {
        val inset = effectiveBottomInset(navigationBarInsetPx, systemGestureInsetPx)
        return if (inset == 0 && navigationBarVisible && previousInsetPx > 0) previousInsetPx else inset
    }

    fun bottomPadding(basePaddingPx: Int, systemInsetPx: Int): Int {
        return basePaddingPx + systemInsetPx.coerceAtLeast(0)
    }
}
