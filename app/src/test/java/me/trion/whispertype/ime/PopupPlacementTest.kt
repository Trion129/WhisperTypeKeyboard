package me.trion.whispertype.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PopupPlacementTest {
    @Test
    fun `popup over the left edge key is clamped on screen`() {
        // "a" key at the left edge, 8 accents wider than the key.
        val x = PopupPlacement.left(anchorLeft = 0, anchorWidth = 100, popupWidth = 800, windowWidth = 1080, marginPx = 10)
        assertEquals(10, x)
    }

    @Test
    fun `popup over the right edge key is clamped on screen`() {
        val x = PopupPlacement.left(anchorLeft = 980, anchorWidth = 100, popupWidth = 800, windowWidth = 1080, marginPx = 10)
        assertEquals(1080 - 800 - 10, x)
    }

    @Test
    fun `popup in the middle stays centered`() {
        val x = PopupPlacement.left(anchorLeft = 500, anchorWidth = 100, popupWidth = 300, windowWidth = 1080, marginPx = 10)
        assertEquals(400, x)
    }

    @Test
    fun `cells keep natural width when the row fits`() {
        assertEquals(120, PopupPlacement.cellWidth(count = 3, naturalCellWidth = 120, fixedWidth = 60, availableWidth = 1000))
    }

    @Test
    fun `cells shrink so eight accents fit a narrow screen`() {
        val cell = PopupPlacement.cellWidth(count = 8, naturalCellWidth = 130, fixedWidth = 100, availableWidth = 1060)
        assertTrue(cell * 8 + 100 <= 1060)
    }
}
