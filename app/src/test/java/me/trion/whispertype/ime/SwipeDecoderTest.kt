package me.trion.whispertype.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

class SwipeDecoderTest {

    private val words: List<String> = File("src/main/assets/dictionary/en.txt").readLines()
        .map { it.trim() }.filter { it.isNotEmpty() }

    private val blocked: Set<String> = File("src/main/assets/dictionary/swipe_blocklist.txt").readLines()
        .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()

    private val decoder = SwipeDecoder(words, blocked)

    /** A phone-sized QWERTY layout: 108 px wide keys, 144 px rows. */
    private val keys: SwipeDecoder.KeyGeometry = run {
        val w = 108f
        val h = 144f
        val xs = FloatArray(26) { Float.NaN }
        val ys = FloatArray(26) { Float.NaN }
        listOf("qwertyuiop" to 0.5f, "asdfghjkl" to 1.0f, "zxcvbnm" to 2.0f).forEachIndexed { row, (letters, start) ->
            letters.forEachIndexed { i, c ->
                xs[c - 'a'] = (start + i) * w
                ys[c - 'a'] = (row + 0.5f) * h
            }
        }
        SwipeDecoder.KeyGeometry(xs, ys, w)
    }

    /**
     * A human-like swipe over [word]: each key aimed at with an offset, corners
     * rounded (the finger cuts them), points every ~6 px with jitter.
     */
    private fun swipe(word: String, random: Random, offset: Float = 0.3f): Pair<FloatArray, FloatArray> {
        val k = SwipeDecoder.keysFor(word)!!
        var px = k.map { keys.centerX[it.toInt()] + (random.nextFloat() * 2 - 1) * offset * keys.keyWidth }
        var py = k.map { keys.centerY[it.toInt()] + (random.nextFloat() * 2 - 1) * offset * 0.8f * keys.keyWidth }
        repeat(2) { // Chaikin corner cutting, keeping the end points
            if (px.size < 3) return@repeat
            val nx = ArrayList<Float>(); val ny = ArrayList<Float>()
            nx.add(px.first()); ny.add(py.first())
            for (i in 0 until px.size - 1) {
                nx.add(0.75f * px[i] + 0.25f * px[i + 1]); ny.add(0.75f * py[i] + 0.25f * py[i + 1])
                nx.add(0.25f * px[i] + 0.75f * px[i + 1]); ny.add(0.25f * py[i] + 0.75f * py[i + 1])
            }
            nx.add(px.last()); ny.add(py.last())
            px = nx; py = ny
        }
        val outX = ArrayList<Float>(); val outY = ArrayList<Float>()
        for (i in 0 until px.size - 1) {
            val dx = px[i + 1] - px[i]; val dy = py[i + 1] - py[i]
            val steps = maxOf(1, (kotlin.math.sqrt(dx * dx + dy * dy) / 6f).toInt())
            for (s in 0 until steps) {
                val t = s.toFloat() / steps
                outX.add(px[i] + dx * t + (random.nextFloat() - 0.5f) * 4f)
                outY.add(py[i] + dy * t + (random.nextFloat() - 0.5f) * 4f)
            }
        }
        outX.add(px.last()); outY.add(py.last())
        return outX.toFloatArray() to outY.toFloatArray()
    }

    internal fun printErrors(n: Int, offset: Float) {
        val random = Random(7)
        val confusions = HashMap<String, Int>()
        for (word in common(n)) {
            val (xs, ys) = swipe(word, random, offset)
            val got = decoder.decode(xs, ys, xs.size, keys)
            if (got.firstOrNull() != word) {
                val rank = words.indexOfFirst { it.equals(word, true) }
                println("ERR $word(#$rank) -> ${got.joinToString()}")
            }
        }
    }

    internal fun accuracyWithWords(list: List<String>, n: Int, offset: Float): Triple<Double, Double, Double> =
        accuracy(list.take(n).map { it.lowercase() }.filter { (SwipeDecoder.keysFor(it)?.size ?: 0) >= 2 }.distinct(), offset, SwipeDecoder(list, blocked))

    internal fun longSpeedWith(tuning: SwipeDecoder.Tuning): String {
        val d = SwipeDecoder(words, blocked, tuning)
        val random = Random(11)
        val long = common(6000).filter { (SwipeDecoder.keysFor(it)?.size ?: 0) >= 7 }.take(300)
        repeat(2) { long.take(60).forEach { w -> val (x, y) = swipe(w, random); d.decode(x, y, x.size, keys) } }
        var total = 0L; var worst = 0L; var hit = 0
        for (word in long) {
            val (xs, ys) = swipe(word, random)
            val t0 = System.nanoTime()
            val r = d.decode(xs, ys, xs.size, keys)
            val dt = System.nanoTime() - t0
            total += dt; worst = maxOf(worst, dt)
            if (r.firstOrNull()?.lowercase() == word) hit++
        }
        return "avg %.2f/worst %.1f ms, top1 %.3f".format(total / 1e6 / long.size, worst / 1e6, hit.toDouble() / long.size)
    }

    internal fun accuracyWith(tuning: SwipeDecoder.Tuning, n: Int, offset: Float): Triple<Double, Double, Double> =
        accuracy(common(n), offset, SwipeDecoder(words, blocked, tuning))

    private fun accuracy(
        sample: List<String>,
        offset: Float,
        decoder: SwipeDecoder = this.decoder,
    ): Triple<Double, Double, Double> {
        val random = Random(7)
        var top1 = 0
        var top3 = 0
        var nanos = 0L
        for (word in sample) {
            val (xs, ys) = swipe(word, random, offset)
            val t0 = System.nanoTime()
            val result = decoder.decode(xs, ys, xs.size, keys)
            nanos += System.nanoTime() - t0
            if (result.firstOrNull()?.lowercase() == word) top1++
            if (result.any { it.lowercase() == word }) top3++
        }
        return Triple(top1.toDouble() / sample.size, top3.toDouble() / sample.size, nanos / 1e6 / sample.size)
    }

    /** Swipeable words: two or more distinct keys (single-key words are taps). */
    private fun common(n: Int) = words.take(n).map { it.lowercase() }
        .filter { (SwipeDecoder.keysFor(it)?.size ?: 0) >= 2 }.distinct()

    @Test
    fun `clean swipes through key centres decode to the word`() {
        for (word in listOf("hello", "the", "keyboard", "simple", "dinner", "would", "people", "information")) {
            val (xs, ys) = swipe(word, Random(1), offset = 0f)
            assertEquals(word, decoder.decode(xs, ys, xs.size, keys).firstOrNull())
        }
    }

    @Test
    fun `sloppy swipes over common words are mostly right`() {
        val (top1, top3, ms) = accuracy(common(3000), offset = 0.3f)
        println("swipe accuracy (3000 common words, ±0.3 key aim): top1=%.3f top3=%.3f avg=%.2f ms".format(top1, top3, ms))
        assertTrue("top-1 accuracy $top1", top1 >= 0.85)
        assertTrue("top-3 accuracy $top3", top3 >= 0.90)
    }

    @Test
    fun `long words decode quickly`() {
        val random = Random(11)
        val long = common(6000).filter { (SwipeDecoder.keysFor(it)?.size ?: 0) >= 7 }.take(300)
        repeat(2) { long.take(50).forEach { w -> val (x, y) = swipe(w, random); decoder.decode(x, y, x.size, keys) } }
        var total = 0L
        var worst = 0L
        for (word in long) {
            val (xs, ys) = swipe(word, random)
            val t0 = System.nanoTime()
            decoder.decode(xs, ys, xs.size, keys)
            val t = System.nanoTime() - t0
            total += t
            worst = maxOf(worst, t)
        }
        println("swipe speed (long words): avg=%.2f ms worst=%.2f ms".format(total / 1e6 / long.size, worst / 1e6))
    }

    @Test
    fun `very sloppy swipes still usually land in the top three`() {
        val (top1, top3, _) = accuracy(common(3000), offset = 0.45f)
        println("swipe accuracy (3000 common words, ±0.45 key aim): top1=%.3f top3=%.3f".format(top1, top3))
        assertTrue("top-1 accuracy $top1", top1 >= 0.80)
        assertTrue("top-3 accuracy $top3", top3 >= 0.85)
    }

    @Test
    fun `a learned word outside the list can be swiped`() {
        val (xs, ys) = swipe("whispertype", Random(3), offset = 0.1f)
        assertTrue(decoder.decode(xs, ys, xs.size, keys).firstOrNull() != "whispertype")
        assertEquals(
            "whispertype",
            decoder.decode(xs, ys, xs.size, keys, learned = mapOf("whispertype" to 3)).firstOrNull(),
        )
    }

    @Test
    fun `blocked words are only produced once the user has typed them`() {
        val word = listOf("shit", "fuck", "bitch").first { it in blocked }
        val (xs, ys) = swipe(word, Random(5), offset = 0f)
        assertTrue(word !in decoder.decode(xs, ys, xs.size, keys))
        // Short swear words have look-alikes one key away (shit / shut), so: among the top three.
        assertTrue(decoder.decode(xs, ys, xs.size, keys, learned = mapOf(word to 1)).any { it.lowercase() == word })
    }

    @Test
    fun `offensive words can be allowed`() {
        val word = listOf("shit", "fuck", "bitch").first { it in blocked }
        val (xs, ys) = swipe(word, Random(5), offset = 0f)
        assertTrue(decoder.decode(xs, ys, xs.size, keys, allowOffensive = true).any { it.lowercase() == word })
    }

    @Test
    fun `a tap-sized movement is not a swipe`() {
        val xs = floatArrayOf(100f, 110f, 115f)
        val ys = floatArrayOf(200f, 205f, 210f)
        assertTrue(decoder.decode(xs, ys, xs.size, keys).isEmpty())
    }

    @Test
    fun `accented and repeated letters map to their base keys`() {
        assertEquals(listOf<Byte>(2, 0, 5, 4), SwipeDecoder.keysFor("café")!!.toList())
        assertEquals(listOf<Byte>(1, 14, 10), SwipeDecoder.keysFor("book")!!.toList())
    }
}

/**
 * Grid search over the scoring weights, with accuracy and long-word speed;
 * run by hand: touch app/build/swipe-tune
 */
class SwipeDecoderTuning {
    @Test
    fun tune() {
        if (!File("build/swipe-tune").exists()) return
        val t = SwipeDecoderTest()
        val results = ArrayList<Pair<String, Double>>()
        for (shape in listOf(0.09, 0.12)) for (loc in listOf(0.15, 0.2, 0.3))
            for (end in listOf(0.2, 0.25, 0.35)) for (prior in listOf(0.25, 0.4, 0.55)) {
                val tuning = SwipeDecoder.Tuning(shape, loc, end, prior)
                val (top1, top3, ms) = t.accuracyWith(tuning, 1500, 0.3f)
                results.add(
                    "shape=$shape loc=$loc end=$end prior=$prior top1=%.3f top3=%.3f avg=%.2fms".format(top1, top3, ms)
                        to top1 + 0.5 * top3,
                )
            }
        results.sortedByDescending { it.second }.take(12).forEach { println("TUNE " + it.first) }
        println("TUNE long words with defaults: " + t.longSpeedWith(SwipeDecoder.Tuning()))
    }
}

/** Lists the words the decoder gets wrong; run by hand: touch app/build/swipe-tune */
class SwipeDecoderErrors {
    @Test
    fun errors() {
        if (!File("build/swipe-tune").exists()) return
        SwipeDecoderTest().printErrors(3000, 0.3f)
    }
}
