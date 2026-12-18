package me.trion.whispertype.ime

import android.content.Context

/**
 * Sizing for the iOS-style keyboard and the iPad-style split layout used on
 * wide screens (an unfolded foldable, a tablet, landscape).
 */
object KeyboardMetrics {
    /** Horizontal / vertical space between key caps; the touch area has no gaps. */
    const val KEY_GAP_H_DP = 6f
    const val KEY_GAP_V_DP = 10f

    /** Screens at least this wide get the split option. */
    const val WIDE_SCREEN_DP = 600

    /** Width each half of the split keyboard aims for, per key. */
    private const val SPLIT_KEY_WIDTH_DP = 44f

    fun isWide(context: Context): Boolean =
        context.resources.configuration.screenWidthDp >= WIDE_SCREEN_DP

    /** Row pitch (cap + gap). Full-width rows on a big screen get taller, iPad-like caps. */
    fun rowHeightDp(wide: Boolean, split: Boolean): Int = when {
        wide && !split -> 62
        else -> 54
    }

    /** Weight of the empty middle so each split half keeps phone-sized keys. */
    fun splitGapWeight(context: Context): Float {
        val width = context.resources.configuration.screenWidthDp.toFloat()
        return splitGapWeight(width)
    }

    fun splitGapWeight(screenWidthDp: Float): Float =
        (screenWidthDp / SPLIT_KEY_WIDTH_DP - KeyboardLayout.ROW_WEIGHT).coerceAtLeast(2f)

    /**
     * Inserts a [KeyType.SPACER] gap at the middle of a row (by weight). A space
     * bar that straddles the middle is cut into one space bar per half, like
     * the split keyboard on iPad.
     */
    fun splitRow(row: List<KeyDef>, gapWeight: Float): List<KeyDef> {
        if (row.isEmpty()) return row
        val middle = row.sumOf { it.weight.toDouble() }.toFloat() / 2f
        val out = ArrayList<KeyDef>(row.size + 2)
        var start = 0f
        var inserted = false
        for (key in row) {
            val end = start + key.weight
            if (!inserted) {
                if (start >= middle - EPSILON) {
                    out += gap(gapWeight)
                    inserted = true
                } else if (key.type == KeyType.SPACE && end > middle + EPSILON) {
                    out += key.copy(weight = middle - start)
                    out += gap(gapWeight)
                    out += key.copy(weight = end - middle)
                    inserted = true
                    start = end
                    continue
                }
            }
            out += key
            start = end
        }
        if (!inserted) out += gap(gapWeight)
        return out
    }

    private fun gap(weight: Float) = KeyDef(KeyType.SPACER, weight = weight)

    private const val EPSILON = 0.01f
}
