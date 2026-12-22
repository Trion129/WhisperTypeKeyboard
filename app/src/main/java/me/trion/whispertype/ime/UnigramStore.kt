package me.trion.whispertype.ime

import java.io.File

/**
 * Learned word counts. Read on every keystroke (suggestions) and updated on
 * every word, so the map lives in memory; the file is only read once and is
 * written on a background thread, coalescing bursts of updates. Instances for
 * the same file share one state, so a keyboard view rebuilt mid-session sees
 * the latest counts even before they reach disk.
 *
 * Counts still waiting for the background write are lost if the process is
 * killed first. That is acceptable: at worst the last few learned words are
 * learned again the next time they are typed.
 */
class UnigramStore(private val file: File) {
    private val state: State = synchronized(states) {
        states.getOrPut(file.absolutePath) { State(file) }
    }

    /** The current counts. Cheap: no copy, no disk access. */
    fun snapshot(): Map<String, Int> = state.current()

    fun learn(word: String): Map<String, Int> {
        val normalized = word.lowercase()
        if (normalized.length < 2 || normalized.any { !it.isLetter() }) return state.current()
        return state.update { current ->
            val next = HashMap(current)
            if (!next.containsKey(normalized)) {
                while (next.size >= MAX_ENTRIES) {
                    val drop = next.minWith(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                    next.remove(drop.key)
                }
            }
            next[normalized] = (next[normalized] ?: 0) + 1
            next
        }
    }

    fun clear() {
        state.update { emptyMap() }
    }

    /** Blocks until every update so far is on disk (tests, shutdown). */
    fun flush() {
        writer.submit {}.get()
    }

    private class State(private val file: File) {
        @Volatile private var map: Map<String, Int>? = null
        private var pendingWrite = false

        fun current(): Map<String, Int> = map ?: synchronized(this) {
            map ?: load(file).also { map = it }
        }

        fun update(transform: (Map<String, Int>) -> Map<String, Int>): Map<String, Int> = synchronized(this) {
            val next = transform(current())
            map = next
            if (!pendingWrite) {
                pendingWrite = true
                writer.execute {
                    val toWrite = synchronized(this) {
                        pendingWrite = false
                        map ?: emptyMap()
                    }
                    save(file, toWrite)
                }
            }
            next
        }
    }

    companion object {
        const val MAX_ENTRIES = 2000

        private val states = HashMap<String, State>()

        /** One background writer for all stores; serializes file writes. */
        private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "WhisperType-Unigrams").apply { isDaemon = true }
        }

        private fun load(file: File): Map<String, Int> {
            if (!file.exists()) return emptyMap()
            return try {
                parseObject(file.readText())
            } catch (_: Exception) {
                emptyMap()
            }
        }

        private fun save(file: File, map: Map<String, Int>) {
            try {
                file.parentFile?.mkdirs()
                file.writeText(encodeObject(map))
            } catch (_: Exception) {
            }
        }

        internal fun encodeObject(map: Map<String, Int>): String {
            return map.entries.joinToString(prefix = "{", postfix = "}") { (k, v) ->
                "${jsonString(k)}:$v"
            }
        }

        internal fun parseObject(raw: String): Map<String, Int> {
            val body = raw.trim()
            if (body.isEmpty() || body == "{}") return emptyMap()
            if (!body.startsWith("{") || !body.endsWith("}")) return emptyMap()
            val out = linkedMapOf<String, Int>()
            var i = 1
            val end = body.length - 1
            while (i < end) {
                while (i < end && body[i] != '"') i++
                if (i >= end) break
                i++
                val keySb = StringBuilder()
                while (i < end) {
                    val c = body[i]
                    if (c == '\\') {
                        if (i + 1 >= end) return emptyMap()
                        keySb.append(body[i + 1])
                        i += 2
                    } else if (c == '"') {
                        i++
                        break
                    } else {
                        keySb.append(c)
                        i++
                    }
                }
                while (i < end && (body[i] == ':' || body[i].isWhitespace())) i++
                val numStart = i
                while (i < end && body[i].isDigit()) i++
                val count = body.substring(numStart, i).toIntOrNull() ?: return emptyMap()
                out[keySb.toString()] = count
                while (i < end && body[i] != '"') i++
            }
            return out
        }

        private fun jsonString(value: String): String {
            val sb = StringBuilder("\"")
            for (c in value) {
                when (c) {
                    '\\' -> sb.append("\\\\")
                    '"' -> sb.append("\\\"")
                    else -> sb.append(c)
                }
            }
            sb.append('"')
            return sb.toString()
        }
    }
}
