package me.trion.whispertype.ime

/**
 * Prefix completions from a frequency-ordered word list plus learned words.
 *
 * Runs on every keystroke, so the list is indexed once: lowercase words are
 * kept sorted, and a prefix is answered by a binary search for its range
 * instead of lowercasing and testing all ~10k words each time.
 */
class SuggestionEngine(wordlist: List<String>) {
    /** Rank of each lowercase word (its position in the frequency-ordered list). */
    private val rank: Map<String, Int> = wordlist.withIndex().associate { it.value.lowercase() to it.index }

    /** Distinct lowercase words, sorted, for prefix range lookups. */
    private val sorted: Array<String> = rank.keys.toTypedArray().also { it.sort() }

    private val order = compareByDescending<Pair<String, Int>> { it.second }
        .thenBy { rank[it.first] ?: Int.MAX_VALUE }
        .thenBy { it.first }

    fun suggest(prefix: String, learned: Map<String, Int>, limit: Int = 3): List<String> {
        if (prefix.isBlank() || limit <= 0) return emptyList()
        val needle = prefix.lowercase()

        // Candidates: listed words in the prefix range, then learned words with the prefix.
        val candidates = HashMap<String, Int>()
        var i = lowerBound(needle)
        while (i < sorted.size && sorted[i].startsWith(needle)) {
            val word = sorted[i]
            candidates[word] = learned[word] ?: 0
            i++
        }
        for ((word, count) in learned) {
            if (word.startsWith(needle)) candidates[word] = count
        }

        // Keep only the best [limit]: (learned count desc, list rank asc, word asc).
        val best = ArrayList<Pair<String, Int>>(limit + 1)
        for ((word, count) in candidates) {
            val entry = word to count
            if (best.size == limit && order.compare(entry, best[limit - 1]) >= 0) continue
            var at = best.size
            while (at > 0 && order.compare(entry, best[at - 1]) < 0) at--
            best.add(at, entry)
            if (best.size > limit) best.removeAt(limit)
        }

        val keepCase = prefix.any { it.isUpperCase() }
        val allCaps = keepCase && prefix.length > 1 && prefix.all { it.isUpperCase() }
        return best.map { (word, _) ->
            when {
                !keepCase -> word
                allCaps -> word.uppercase()
                else -> word.replaceFirstChar { it.uppercaseChar() }
            }
        }
    }

    /** First index in [sorted] whose word is >= [key]. */
    private fun lowerBound(key: String): Int {
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid] < key) lo = mid + 1 else hi = mid
        }
        return lo
    }
}
