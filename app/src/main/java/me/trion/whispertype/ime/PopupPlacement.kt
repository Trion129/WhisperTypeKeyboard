package me.trion.whispertype.ime

/**
 * Pure layout math for the long-press popup, so it stays on screen
 * even when a key at the edge has many alternates (issue #9).
 */
object PopupPlacement {
    /**
     * Width for each popup cell. Keeps [naturalCellWidth] when the row fits
     * in [availableWidth]; otherwise shrinks every cell equally so it fits.
     * [fixedWidth] is the popup padding plus all cell margins.
     */
    fun cellWidth(count: Int, naturalCellWidth: Int, fixedWidth: Int, availableWidth: Int): Int {
        if (count <= 0) return naturalCellWidth
        val fit = (availableWidth - fixedWidth) / count
        return minOf(naturalCellWidth, fit).coerceAtLeast(1)
    }

    /** Left edge: centered over the anchor, then clamped into the window. */
    fun left(anchorLeft: Int, anchorWidth: Int, popupWidth: Int, windowWidth: Int, marginPx: Int): Int {
        val centered = anchorLeft + (anchorWidth - popupWidth) / 2
        val max = windowWidth - popupWidth - marginPx
        if (max < marginPx) return ((windowWidth - popupWidth) / 2).coerceAtLeast(0)
        return centered.coerceIn(marginPx, max)
    }
}
