package me.trion.whispertype.ime

/**
 * One finger's touch on a letter key: records its path and decides whether it
 * is a swipe or just a tap.
 *
 * A key types its letter on touch-down, and a swipe takes that letter back and
 * types a word instead, so a tap mistaken for a swipe garbles the text ("o"
 * with a small slide down turned into "OK"). Fast taps often slide, so the
 * touch only becomes a swipe once it is clearly one:
 *  - it has passed over [Tuning.minKeys] different letter keys (a slide onto
 *    the neighbouring key is a sloppy tap, not a word);
 *  - it has been [Tuning.minTravel] key widths away from where it went down,
 *    or [Tuning.minTravelTyping] right after a tapped letter;
 *  - it has lasted [Tuning.minMillis].
 *
 * Pure Kotlin (no Android types) so it can be unit tested on the JVM.
 */
class SwipeTouch(
    x: Float,
    y: Float,
    private val downTime: Long,
    /** The touch started within [Tuning.typingMillis] of a tapped letter: probably another letter. */
    private val whileTyping: Boolean,
    private val tuning: Tuning = Tuning(),
    /** Movement (in the path's units) too small to look at the keys for. */
    private val slop: Float = 0f,
    /** The letter keys, in the path's coordinates; read once, and only for a touch that slides. */
    private val keyGeometry: () -> SwipeDecoder.KeyGeometry?,
) {
    data class Tuning(
        val minKeys: Int = 3,
        /** A key counts as passed when the path comes this close to its centre, in key widths. */
        val keyRadius: Float = 0.6f,
        val minTravel: Float = 1f,
        val minTravelTyping: Float = 2f,
        val minMillis: Long = 80,
        val typingMillis: Long = 350,
    )

    var xs = FloatArray(256)
        private set
    var ys = FloatArray(256)
        private set
    var count = 0
        private set

    /** The touch is a swipe; it stays one until the finger lifts. */
    var isSwipe = false
        private set

    /** The farthest this touch has been from where it went down. */
    var farthest = 0f
        private set

    private var isTap = false
    private var keys: SwipeDecoder.KeyGeometry? = null

    /** Letters passed so far, one bit each. */
    private var passed = 0

    init {
        record(x, y)
    }

    /** Another key was pressed while this finger was down: it stays a tap. */
    fun keepAsTap() {
        if (!isSwipe) isTap = true
    }

    /** Adds the next point of the path; true once the touch is a swipe. */
    fun add(x: Float, y: Float, time: Long): Boolean {
        farthest = maxOf(farthest, distance(xs[0], ys[0], x, y))
        if (isTap) return false
        record(x, y)
        if (isSwipe) return true
        if (farthest < slop) return false
        val keys = keys ?: keyGeometry()?.also {
            keys = it
            for (i in 0 until count - 1) pass(it, xs[i], ys[i])
        }
        if (keys == null) {
            isTap = true
            return false
        }
        pass(keys, x, y)
        val travel = if (whileTyping) tuning.minTravelTyping else tuning.minTravel
        isSwipe = Integer.bitCount(passed) >= tuning.minKeys &&
            farthest >= travel * keys.keyWidth &&
            time - downTime >= tuning.minMillis
        return isSwipe
    }

    private fun record(x: Float, y: Float) {
        if (count == xs.size) {
            xs = xs.copyOf(count * 2)
            ys = ys.copyOf(count * 2)
        }
        xs[count] = x
        ys[count] = y
        count++
    }

    private fun pass(keys: SwipeDecoder.KeyGeometry, x: Float, y: Float) {
        var nearest = -1
        var nearestDistance = tuning.keyRadius * keys.keyWidth
        for (letter in 0 until 26) {
            if (!keys.has(letter)) continue
            val d = distance(x, y, keys.centerX[letter], keys.centerY[letter])
            if (d < nearestDistance) {
                nearest = letter
                nearestDistance = d
            }
        }
        if (nearest >= 0) passed = passed or (1 shl nearest)
    }

    private fun distance(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x1 - x2
        val dy = y1 - y2
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }
}
