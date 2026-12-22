package me.trion.whispertype.ime

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Swipe ("glide") typing: turns a finger path across the letter keys into
 * the most likely words.
 *
 * The method is SHARK2 (Zhai & Kristensson, 2004), as used by FlorisBoard's
 * StatisticalGlideTypingClassifier (Apache-2.0) and described in
 * AnySoftKeyboard pull request #1870. Each word has an ideal path: straight
 * lines through the centres of its letters' keys. The finger path and each
 * candidate's ideal path are resampled to [SAMPLES] evenly spaced points and
 * compared two ways:
 *  - shape: both paths scaled to the same size and centred, so a word drawn
 *    small or off to one side still matches;
 *  - location: the raw paths, so the path has to pass over the right keys.
 * Each distance is turned into a Gaussian log-likelihood and added to the
 * word's prior (its rank in the frequency-ordered list, boosted by how often
 * the user has typed it). The lowest cost wins.
 *
 * Only words whose first and last letters are near the path's ends, and
 * whose ideal path has a similar length, are scored, so a decode looks at a
 * few hundred of the ~10k words.
 *
 * Pure Kotlin (no Android types) so it can be unit tested on the JVM.
 */
class SwipeDecoder(
    wordlist: List<String>,
    /** Offensive words (lowercase): not produced unless the user has typed them, or the caller allows them. */
    private val offensive: Set<String> = emptySet(),
    private val tuning: Tuning = Tuning(),
) {

    /** Scoring weights; the defaults were tuned on simulated sloppy swipes (see SwipeDecoderTest). */
    data class Tuning(
        /** Spread of the shape distance (paths scaled to a unit box). */
        val shapeSigma: Double = 0.12,
        /** Spread of the location distance, in key widths. */
        val locationSigma: Double = 0.2,
        /** Spread of the start / end point distance to the word's first / last key, in key widths. */
        val endSigma: Double = 0.25,
        /** Weight of the word-frequency prior. */
        val priorWeight: Double = 0.4,
        /**
         * Location distance by dynamic time warping (within [dtwBand] samples)
         * instead of point-by-point, so uneven finger speed and cut corners do
         * not misalign the paths.
         */
        val dtw: Boolean = true,
        val dtwBand: Int = 6,
        /** Keys nearest the path's first / last point that may be the word's first / last letter. */
        val startKeys: Int = 2,
        val endKeys: Int = 2,
    )

    /** Reused DTW rows (decode runs on one thread at a time). */
    private val dtwPrev = DoubleArray(SAMPLES)
    private val dtwCur = DoubleArray(SAMPLES)

    /**
     * Key centres for the letters a..z, in any coordinate space shared with
     * the path; NaN for a letter that has no key on the current layout.
     */
    class KeyGeometry(val centerX: FloatArray, val centerY: FloatArray, val keyWidth: Float) {
        init {
            require(centerX.size == 26 && centerY.size == 26)
        }

        fun has(letter: Int): Boolean = !centerX[letter].isNaN() && !centerY[letter].isNaN()
    }

    /** [text] as the list spells it ("don't", "John"); [key] its lowercase form. */
    private class Word(val text: String, val key: String, val keys: ByteArray, val rank: Int)

    private class Scored(val word: Word, val partial: Double)

    /** Fills [px] / [py] with the key centres along [word]; 0 if a letter has no key. */
    private fun keyPath(word: Word, keys: KeyGeometry, px: FloatArray, py: FloatArray): Int {
        var n = 0
        for (k in word.keys) {
            if (!keys.has(k.toInt())) return 0
            px[n] = keys.centerX[k.toInt()]
            py[n] = keys.centerY[k.toInt()]
            n++
        }
        return n
    }

    private val words: List<Word>

    /** Word indices by (first letter * 26 + last letter). */
    private val byEnds: Array<IntArray>

    private val listed: Set<String>

    init {
        val seen = HashSet<String>()
        val list = ArrayList<Word>()
        wordlist.forEachIndexed { rank, raw ->
            val word = raw.trim()
            val key = word.lowercase()
            val keys = keysFor(key) ?: return@forEachIndexed
            if (seen.add(key)) list.add(Word(word, key, keys, rank))
        }
        words = list
        listed = seen
        val buckets = Array(26 * 26) { ArrayList<Int>() }
        list.forEachIndexed { i, w -> buckets[w.keys.first() * 26 + w.keys.last()].add(i) }
        byEnds = Array(buckets.size) { buckets[it].toIntArray() }
    }

    /**
     * The best [limit] words for the path ([xs], [ys], first [count] points),
     * best first. [learned] maps words the user has typed to how often.
     */
    fun decode(
        xs: FloatArray,
        ys: FloatArray,
        count: Int,
        keys: KeyGeometry,
        learned: Map<String, Int> = emptyMap(),
        limit: Int = 3,
        allowOffensive: Boolean = false,
    ): List<String> {
        if (count < 2 || limit <= 0) return emptyList()
        val keyWidth = keys.keyWidth
        val userLength = pathLength(xs, ys, count)
        if (userLength < keyWidth * MIN_PATH_KEYS) return emptyList()

        val userX = FloatArray(SAMPLES)
        val userY = FloatArray(SAMPLES)
        resample(xs, ys, count, userX, userY)
        val userShapeX = userX.copyOf()
        val userShapeY = userY.copyOf()
        normalize(userShapeX, userShapeY)

        val starts = nearKeys(xs[0], ys[0], keys, tuning.startKeys)
        val ends = nearKeys(xs[count - 1], ys[count - 1], keys, tuning.endKeys)

        val candidates = ArrayList<Word>()
        for (s in starts) for (e in ends) byEnds[s * 26 + e].forEach { candidates.add(words[it]) }
        // Words the user types that are not in the list (names, slang).
        for ((text, times) in learned) {
            if (times < 2 || text in listed) continue
            val k = keysFor(text) ?: continue
            if (k.first().toInt() in starts && k.last().toInt() in ends) candidates.add(Word(text, text, k, LEARNED_RANK))
        }

        val idealX = FloatArray(SAMPLES)
        val idealY = FloatArray(SAMPLES)
        val pointsX = FloatArray(MAX_WORD_KEYS)
        val pointsY = FloatArray(MAX_WORD_KEYS)
        val lengthSlack = LENGTH_SLACK_KEYS * keyWidth + LENGTH_SLACK_RATIO * userLength

        // Pass 1: the cheap parts of each word's cost (shape, end points, prior).
        // The location part is never negative, so this is a lower bound on the full cost.
        val scored = ArrayList<Scored>(candidates.size)
        for (word in candidates) {
            if (word.keys.size > MAX_WORD_KEYS) continue
            if (!allowOffensive && word.key in offensive && (learned[word.key] ?: 0) == 0) continue
            val n = keyPath(word, keys, pointsX, pointsY)
            if (n == 0) continue
            val idealLength = pathLength(pointsX, pointsY, n)
            if (kotlin.math.abs(idealLength - userLength) > lengthSlack) continue

            resample(pointsX, pointsY, n, idealX, idealY)
            normalize(idealX, idealY)
            val shape = meanDistance(userShapeX, userShapeY, idealX, idealY)
            val first = word.keys.first().toInt()
            val last = word.keys.last().toInt()
            val endMiss = (
                dist(xs[0], ys[0], keys.centerX[first], keys.centerY[first]) +
                    dist(xs[count - 1], ys[count - 1], keys.centerX[last], keys.centerY[last])
                ) / (2 * keyWidth)
            val times = learned[word.key] ?: 0
            val prior = -ln(word.rank + RANK_OFFSET) + LEARNED_WEIGHT * ln(1.0 + times)
            val partial = 0.5 * sq(shape / tuning.shapeSigma) +
                0.5 * sq(endMiss / tuning.endSigma) -
                tuning.priorWeight * prior
            scored.add(Scored(word, partial))
        }
        scored.sortBy { it.partial }

        // Pass 2: the location distance (the expensive part), best candidates first;
        // stop once no remaining word can beat the current top [limit].
        val best = ArrayList<Pair<String, Double>>(limit + 1)
        for (c in scored) {
            val bar = if (best.size == limit) best[limit - 1].second else Double.MAX_VALUE
            if (c.partial >= bar) break
            if (best.any { it.first == c.word.text }) continue
            val n = keyPath(c.word, keys, pointsX, pointsY)
            resample(pointsX, pointsY, n, idealX, idealY)
            // The location term may use up to this much before the word is out.
            val budget = if (bar == Double.MAX_VALUE) Double.MAX_VALUE
            else sqrt(2.0 * (bar - c.partial)) * tuning.locationSigma * keyWidth
            val raw = if (tuning.dtw) dtwDistance(userX, userY, idealX, idealY, tuning.dtwBand, budget)
            else meanDistance(userX, userY, idealX, idealY)
            if (raw >= budget) continue
            val location = raw / keyWidth
            val cost = c.partial + 0.5 * sq(location / tuning.locationSigma)
            if (cost >= bar) continue
            var at = best.size
            while (at > 0 && cost < best[at - 1].second) at--
            best.add(at, c.word.text to cost)
            if (best.size > limit) best.removeAt(limit)
        }
        return best.map { it.first }
    }

    /**
     * Mean point distance along the best monotonic alignment of the two
     * paths, each point allowed to match within [band] samples of its own index.
     */
    private fun dtwDistance(
        ax: FloatArray,
        ay: FloatArray,
        bx: FloatArray,
        by: FloatArray,
        band: Int,
        /** Give up (returning at least this) once the mean distance must exceed it. */
        budget: Double = Double.MAX_VALUE,
    ): Double {
        val n = ax.size
        val inf = Double.MAX_VALUE / 4
        var prev = dtwPrev
        var cur = dtwCur
        for (j in 0 until n) prev[j] = inf
        for (i in 0 until n) {
            val lo = maxOf(0, i - band)
            val hi = minOf(n - 1, i + band)
            for (j in 0 until n) cur[j] = inf
            for (j in lo..hi) {
                val d = dist(ax[i], ay[i], bx[j], by[j]).toDouble()
                val best = when {
                    i == 0 && j == 0 -> 0.0
                    else -> minOf(
                        if (i > 0) prev[j] else inf,
                        if (j > 0) cur[j - 1] else inf,
                        if (i > 0 && j > 0) prev[j - 1] else inf,
                    )
                }
                cur[j] = best + d
            }
            // Every alignment passes through row i, so its cheapest cell bounds the total.
            if (budget != Double.MAX_VALUE) {
                var rowMin = inf
                for (j in lo..hi) if (cur[j] < rowMin) rowMin = cur[j]
                if (rowMin / n >= budget) return budget
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[n - 1] / n
    }

    /** The letters whose keys are nearest to ([x], [y]): the [NEAR_KEYS] closest. */
    private fun nearKeys(x: Float, y: Float, keys: KeyGeometry, n: Int): Set<Int> {
        val order = (0 until 26).filter { keys.has(it) }
            .sortedBy { sq((keys.centerX[it] - x).toDouble()) + sq((keys.centerY[it] - y).toDouble()) }
        return order.take(n).toSet()
    }

    companion object {
        /** Points each path is resampled to. */
        const val SAMPLES = 48

        /** Longest word (in distinct consecutive keys) that is scored. */
        private const val MAX_WORD_KEYS = 24

        /** A path shorter than this many key widths is not a swipe. */
        private const val MIN_PATH_KEYS = 0.5f

        /** Ideal path length may differ by this many key widths plus a share of the path. */
        private const val LENGTH_SLACK_KEYS = 2.0f
        private const val LENGTH_SLACK_RATIO = 0.35f

        /** Zipf-style prior: -ln(rank + offset). */
        private const val RANK_OFFSET = 30.0
        private const val LEARNED_WEIGHT = 0.7

        /** Prior rank given to learned words that are not in the list. */
        private const val LEARNED_RANK = 3000

        /**
         * Letter indices (0 = a) of [word], repeated letters collapsed and
         * apostrophes skipped ("don't" is swiped d-o-n-t); null if it has a
         * letter with no a-z key.
         */
        internal fun keysFor(word: String): ByteArray? {
            if (word.isEmpty()) return null
            val out = ArrayList<Byte>(word.length)
            for (c in word) {
                if (c == '\'' || c == '\u2019') continue
                val base = baseLetter(c) ?: return null
                val k = (base - 'a').toByte()
                if (out.isEmpty() || out.last() != k) out.add(k)
            }
            return if (out.isEmpty()) null else out.toByteArray()
        }

        private fun baseLetter(c: Char): Char? {
            val lc = c.lowercaseChar()
            if (lc in 'a'..'z') return lc
            val stripped = java.text.Normalizer.normalize(lc.toString(), java.text.Normalizer.Form.NFD)[0]
            return if (stripped in 'a'..'z') stripped else null
        }

        private fun sq(v: Double) = v * v

        internal fun pathLength(xs: FloatArray, ys: FloatArray, count: Int): Float {
            var total = 0f
            for (i in 1 until count) total += dist(xs[i - 1], ys[i - 1], xs[i], ys[i])
            return total
        }

        private fun dist(x1: Float, y1: Float, x2: Float, y2: Float): Float {
            val dx = x1 - x2
            val dy = y1 - y2
            return sqrt(dx * dx + dy * dy)
        }

        /** [count] points resampled to [SAMPLES] points evenly spaced along the path. */
        internal fun resample(xs: FloatArray, ys: FloatArray, count: Int, outX: FloatArray, outY: FloatArray) {
            val total = pathLength(xs, ys, count)
            if (count < 2 || total <= 0f) {
                outX.fill(xs[0])
                outY.fill(ys[0])
                return
            }
            val step = total / (SAMPLES - 1)
            outX[0] = xs[0]
            outY[0] = ys[0]
            var out = 1
            var travelled = 0f // distance from the path start to point i
            var i = 0
            while (out < SAMPLES - 1 && i < count - 1) {
                val segment = dist(xs[i], ys[i], xs[i + 1], ys[i + 1])
                val target = out * step
                if (segment > 0f && travelled + segment >= target) {
                    val t = (target - travelled) / segment
                    outX[out] = xs[i] + (xs[i + 1] - xs[i]) * t
                    outY[out] = ys[i] + (ys[i + 1] - ys[i]) * t
                    out++
                } else {
                    travelled += segment
                    i++
                }
            }
            while (out < SAMPLES) {
                outX[out] = xs[count - 1]
                outY[out] = ys[count - 1]
                out++
            }
        }

        /** Centres the points on their bounding box and scales its longest side to 1. */
        internal fun normalize(xs: FloatArray, ys: FloatArray) {
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            for (i in xs.indices) {
                minX = min(minX, xs[i]); maxX = max(maxX, xs[i])
                minY = min(minY, ys[i]); maxY = max(maxY, ys[i])
            }
            val side = max(max(maxX - minX, maxY - minY), 1e-3f)
            val cx = (minX + maxX) / 2f
            val cy = (minY + maxY) / 2f
            for (i in xs.indices) {
                xs[i] = (xs[i] - cx) / side
                ys[i] = (ys[i] - cy) / side
            }
        }

        private fun meanDistance(ax: FloatArray, ay: FloatArray, bx: FloatArray, by: FloatArray): Double {
            var total = 0.0
            for (i in ax.indices) total += dist(ax[i], ay[i], bx[i], by[i])
            return total / ax.size
        }
    }
}
