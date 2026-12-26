package me.trion.whispertype.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** Replays touches on the letter keys: which ones are swipes, and which are taps. */
class SwipeTouchTest {

    /** The app's letter rows on a 360 dp wide phone at 3 px/dp: 48 dp keys, 6 dp between rows. */
    private val keys: SwipeDecoder.KeyGeometry = run {
        val width = 1080f - 18f
        val xs = FloatArray(26) { Float.NaN }
        val ys = FloatArray(26) { Float.NaN }
        fun row(letters: String, y: Float, before: Float, units: Float) = letters.forEachIndexed { i, c ->
            xs[c - 'a'] = 9f + (before + i + 0.5f) * width / units
            ys[c - 'a'] = y
        }
        row("qwertyuiop", 72f, 0f, 10f)
        row("asdfghjkl", 234f, 0f, 9f)
        row("zxcvbnm", 396f, 1.4f, 9.8f) // between shift and backspace
        SwipeDecoder.KeyGeometry(xs, ys, width / 10f)
    }
    private val w = keys.keyWidth

    private class Point(val x: Float, val y: Float)

    private fun center(c: Char, dx: Float = 0f, dy: Float = 0f) =
        Point(keys.centerX[c - 'a'] + dx * w, keys.centerY[c - 'a'] + dy * w)

    /** The finger moves along [path] in [millis], reported every 8 ms, then lifts. */
    private fun touch(path: List<Point>, millis: Long, whileTyping: Boolean = false): SwipeTouch {
        val touch = SwipeTouch(path[0].x, path[0].y, 1000L, whileTyping) { keys }
        val lengths = path.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }
        val total = lengths.sum()
        for (t in (8..millis step 8) + millis) {
            var left = total * t / millis
            var i = 0
            while (i < lengths.size - 1 && left > lengths[i]) left -= lengths[i++]
            val part = if (lengths[i] > 0f) (left / lengths[i]).coerceAtMost(1f) else 0f
            touch.add(
                path[i].x + (path[i + 1].x - path[i].x) * part,
                path[i].y + (path[i + 1].y - path[i].y) * part,
                1000L + t,
            )
        }
        return touch
    }

    /** A swipe over [word] as a hand draws it: keys missed by up to 0.3 key widths, corners cut. */
    private fun handDrawn(word: String, random: Random): List<Point> {
        fun miss() = (random.nextFloat() * 2 - 1) * 0.3f
        var path = SwipeDecoder.keysFor(word)!!.map { center('a' + it.toInt(), miss(), miss()) }
        repeat(2) {
            if (path.size < 3) return@repeat
            val cut = path.zipWithNext { a, b ->
                listOf(
                    Point(0.75f * a.x + 0.25f * b.x, 0.75f * a.y + 0.25f * b.y),
                    Point(0.25f * a.x + 0.75f * b.x, 0.25f * a.y + 0.75f * b.y),
                )
            }.flatten()
            path = listOf(path.first()) + cut + path.last()
        }
        return path
    }

    /** Duration at an ordinary to quick finger speed, 10 to 25 key widths per second. */
    private fun duration(path: List<Point>, random: Random): Long {
        val length = path.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }.sum() / w
        return (1000 * length / (10 + 15 * random.nextFloat())).toLong().coerceAtLeast(16)
    }

    @Test
    fun `a tap on O that slides down is not OK`() {
        // The slide that used to start a swipe: the decoder really does read "OK" from it.
        val path = listOf(center('o'), center('o', 0.1f, 0.55f))
        val words = File("src/main/assets/dictionary/en.txt").readLines().map { it.trim() }.filter { it.isNotEmpty() }
        val decoded = SwipeDecoder(words).decode(
            path.map { it.x }.toFloatArray(), path.map { it.y }.toFloatArray(), 2, keys,
        )
        assertEquals("OK", decoded.first())

        assertFalse(touch(path, 60).isSwipe)
    }

    @Test
    fun `a tap may slide more than a key in any direction, from anywhere on the key`() {
        val random = Random(3)
        var swipes = 0
        repeat(20_000) {
            val key = 'a' + random.nextInt(26)
            val start = center(key, random.nextFloat() - 0.5f, (random.nextFloat() - 0.5f) * 1.3f)
            val angle = random.nextFloat() * 2 * PI
            val slide = 1.2f * w * random.nextFloat()
            val end = Point(start.x + slide * cos(angle).toFloat(), start.y + slide * sin(angle).toFloat())
            if (touch(listOf(start, end), 30L + random.nextInt(120)).isSwipe) swipes++
        }
        assertTrue("$swipes of 20000 sliding taps became swipes", swipes <= 40)
    }

    @Test
    fun `the second tap of a double letter never becomes a swipe`() {
        val random = Random(9)
        repeat(20_000) {
            val start = center('a' + random.nextInt(26), random.nextFloat() - 0.5f, (random.nextFloat() - 0.5f) * 1.3f)
            val angle = random.nextFloat() * 2 * PI
            val slide = 1.9f * w * random.nextFloat()
            val end = Point(start.x + slide * cos(angle).toFloat(), start.y + slide * sin(angle).toFloat())
            assertFalse(touch(listOf(start, end), 30L + random.nextInt(270), whileTyping = true).isSwipe)
        }
    }

    @Test
    fun `sliding onto the neighbouring key is still a tap, however slow`() {
        for (pair in listOf("ok", "ko", "we", "as", "er", "lk", "io", "op", "nm", "hj")) {
            for (millis in listOf(40L, 100L, 250L, 600L)) {
                val path = listOf(center(pair[0]), center(pair[1]))
                assertFalse("$pair in $millis ms", touch(path, millis).isSwipe)
            }
        }
    }

    @Test
    fun `a flick too short to be a word is a tap`() {
        assertFalse(touch(listOf(center('q'), center('r')), 60).isSwipe)
        assertTrue(touch(listOf(center('q'), center('r')), 160).isSwipe)
    }

    @Test
    fun `real swipes over three or more keys are recognized`() {
        val random = Random(5)
        val words = File("src/main/assets/dictionary/en.txt").readLines().take(3000)
            .map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
            .filter { (SwipeDecoder.keysFor(it)?.distinct()?.size ?: 0) >= 3 }
        val missed = ArrayList<String>()
        for (word in words) {
            val path = handDrawn(word, random)
            if (!touch(path, duration(path, random)).isSwipe) missed.add(word)
        }
        println("swipes missed: ${missed.size} of ${words.size} words: $missed")
        assertTrue("missed ${missed.size} of ${words.size}: $missed", missed.size <= words.size / 100)
    }

    @Test
    fun `short words between far keys can be swiped`() {
        for (word in listOf("to", "is", "in", "it", "my", "up", "so", "he", "the", "was", "you")) {
            val path = SwipeDecoder.keysFor(word)!!.map { center('a' + it.toInt()) }
            assertTrue(word, touch(path, 200).isSwipe)
        }
    }

    @Test
    fun `right after a tapped letter a swipe has to go farther`() {
        val was = "was".map { center(it) }
        assertTrue(touch(was, 200).isSwipe)
        assertFalse(touch(was, 200, whileTyping = true).isSwipe)
        val hello = "helo".map { center(it) }
        assertTrue(touch(hello, 300, whileTyping = true).isSwipe)
    }

    @Test
    fun `the whole path is kept for decoding, from the touch-down on`() {
        val swipe = touch("helo".map { center(it) }, 320)
        assertTrue(swipe.isSwipe)
        assertEquals(42, swipe.count) // the touch-down, 40 moves, the lift
        assertEquals(center('h').x, swipe.xs[0], 0.01f)
        assertEquals(center('o').x, swipe.xs[swipe.count - 1], 0.01f)
    }

    @Test
    fun `a touch stays a tap once another key is pressed`() {
        val touch = SwipeTouch(center('k').x, center('k').y, 0L, whileTyping = false) { keys }
        touch.keepAsTap()
        "kgfa".forEachIndexed { i, c -> assertFalse(touch.add(center(c).x, center(c).y, 100L * i)) }

        val swipe = touch("helo".map { center(it) }, 300)
        swipe.keepAsTap()
        assertTrue("a swipe under way is not undone", swipe.isSwipe)
    }

    @Test
    fun `a tap that does not slide never looks at the keys`() {
        val touch = SwipeTouch(0f, 0f, 0L, whileTyping = false, slop = w / 2) { error("looked at the keys") }
        assertFalse(touch.add(w / 3, 0f, 200))
    }
}
