package me.trion.whispertype.ime

/**
 * Prefix completions from a frequency-ordered word list plus learned words.
 *
 * Runs on every keystroke over ~90k words, so the list is indexed once:
 *  - each distinct lowercase form is kept once, sorted, in flat arrays, with
 *    its rank (position in the list) and the spelling to show ("don't",
 *    "John", "I'm");
 *  - a prefix is answered by a binary search for its range;
 *  - one- and two-letter prefixes, whose ranges hold thousands of words,
 *    have their best words precomputed, so no keystroke scans a big range.
 *
 * Words in [offensive] (lowercase) are not suggested unless the user has
 * typed them, or the caller allows them.
 */
class SuggestionEngine(wordlist: List<String>, private val offensive: Set<String> = emptySet()) {

    /** Distinct lowercase forms, sorted. */
    private val keys: Array<String>

    /** Spelling shown for each key: the list's most frequent form. */
    private val display: Array<String>

    /** List position of each key's most frequent form (lower = more common). */
    private val ranks: IntArray

    /** Key indices of the best [CACHED] words for each one- and two-letter prefix, offensive words left out. */
    private val shortPrefixBest = HashMap<String, IntArray>()

    init {
        val bestForm = HashMap<String, Pair<String, Int>>(wordlist.size * 2)
        wordlist.forEachIndexed { rank, raw ->
            val word = raw.trim()
            if (word.isEmpty()) return@forEachIndexed
            val key = word.lowercase()
            if (key !in bestForm) bestForm[key] = word to rank
        }
        keys = bestForm.keys.toTypedArray().also { it.sort() }
        display = Array(keys.size) { bestForm.getValue(keys[it]).first }
        ranks = IntArray(keys.size) { bestForm.getValue(keys[it]).second }

        // Precompute the short prefixes: walk the sorted keys once.
        val buckets = HashMap<String, MutableList<Int>>()
        for (i in keys.indices) {
            if (keys[i] in offensive) continue
            for (len in 1..2) {
                if (keys[i].length < len) continue
                buckets.getOrPut(keys[i].substring(0, len)) { ArrayList() }.add(i)
            }
        }
        for ((prefix, indices) in buckets) {
            shortPrefixBest[prefix] = indices.sortedBy { ranks[it] }.take(CACHED).toIntArray()
        }
    }

    /**
     * Up to [limit] completions of [prefix], best first: words the user has
     * typed more often first ([learned], lowercase -> count), then by list rank.
     */
    fun suggest(
        prefix: String,
        learned: Map<String, Int>,
        limit: Int = 3,
        allowOffensive: Boolean = false,
    ): List<String> {
        if (prefix.isBlank() || limit <= 0) return emptyList()
        val needle = prefix.lowercase()

        val candidates = HashMap<String, Candidate>()
        fun consider(i: Int) {
            val key = keys[i]
            if (!allowOffensive && key in offensive && (learned[key] ?: 0) == 0) return
            candidates[key] = Candidate(display[i], learned[key] ?: 0, ranks[i], exact = key == needle)
        }
        val cached = if (!allowOffensive && limit <= CACHED && needle.length <= 2) shortPrefixBest[needle] else null
        if (cached != null) {
            // Unlearned words are ordered by rank alone, so the precomputed best
            // [CACHED] (>= limit) cover them; learned words are added below.
            cached.forEach { consider(it) }
            // The word exactly as typed ranks first even if it is not among them.
            indexOf(needle).let { if (it >= 0) consider(it) }
        } else {
            var i = lowerBound(needle)
            while (i < keys.size && keys[i].startsWith(needle)) {
                consider(i)
                i++
            }
        }
        for ((word, count) in learned) {
            if (!word.startsWith(needle)) continue
            val i = indexOf(word)
            if (i >= 0) consider(i) else candidates[word] = Candidate(word, count, Int.MAX_VALUE, exact = word == needle)
        }

        // Keep only the best [limit]: (the word exactly as typed, learned count desc, list rank asc, word asc).
        val best = ArrayList<Candidate>(limit + 1)
        for (c in candidates.values) {
            if (best.size == limit && order.compare(c, best[limit - 1]) >= 0) continue
            var at = best.size
            while (at > 0 && order.compare(c, best[at - 1]) < 0) at--
            best.add(at, c)
            if (best.size > limit) best.removeAt(limit)
        }

        val keepCase = prefix.any { it.isUpperCase() }
        val allCaps = keepCase && prefix.length > 1 && prefix.all { !it.isLetter() || it.isUpperCase() }
        return best.map { c ->
            when {
                allCaps -> c.text.uppercase()
                keepCase -> c.text.replaceFirstChar { it.uppercaseChar() }
                else -> c.text
            }
        }
    }

    private class Candidate(val text: String, val count: Int, val rank: Int, val exact: Boolean)

    /** A complete word typed exactly comes first ("grandma" before "grandmaster"). */
    private val order = compareByDescending<Candidate> { it.exact }
        .thenByDescending { it.count }
        .thenBy { it.rank }
        .thenBy { it.text.lowercase() }

    private fun indexOf(key: String): Int {
        val i = lowerBound(key)
        return if (i < keys.size && keys[i] == key) i else -1
    }

    /** First index in [keys] whose key is >= [key]. */
    private fun lowerBound(key: String): Int {
        var lo = 0
        var hi = keys.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (keys[mid] < key) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private companion object {
        /** Words kept per short prefix; at least any suggestion limit in use. */
        const val CACHED = 8
    }
}
