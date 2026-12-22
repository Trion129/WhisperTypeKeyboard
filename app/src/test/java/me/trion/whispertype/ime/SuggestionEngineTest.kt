package me.trion.whispertype.ime

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SuggestionEngineTest {

    private val words = listOf("the", "then", "there", "they", "theme", "hello", "help", "world")
    private val engine = SuggestionEngine(words)

    @Test
    fun `blank prefix is empty`() {
        assertTrue(engine.suggest("", emptyMap()).isEmpty())
        assertTrue(engine.suggest("   ", emptyMap()).isEmpty())
    }

    @Test
    fun `prefix match uses wordlist order`() {
        assertEquals(listOf("the", "then", "there"), engine.suggest("th", emptyMap()))
    }

    @Test
    fun `learned count ranks above wordlist order`() {
        assertEquals(
            listOf("they", "the", "then"),
            engine.suggest("th", mapOf("they" to 5))
        )
    }

    @Test
    fun `learned-only word appears after listed words with equal count`() {
        val result = engine.suggest("th", mapOf("thx" to 0), limit = 10)
        assertTrue(result.contains("thx"))
        assertEquals("thx", result.last())
        assertTrue(result.indexOf("thx") > result.indexOf("the"))
    }

    @Test
    fun `capitalized prefix title-cases results`() {
        assertEquals(listOf("The", "Then", "There"), engine.suggest("Th", emptyMap()))
    }

    @Test
    fun `all-caps prefix uppercases results`() {
        assertEquals(listOf("THE", "THEN", "THERE"), engine.suggest("TH", emptyMap()))
    }

    @Test
    fun `a complete word typed exactly comes first`() {
        val e = SuggestionEngine(listOf("grandmaster", "grandmasters", "grandma"))
        assertEquals(listOf("grandma", "grandmaster", "grandmasters"), e.suggest("grandma", emptyMap()))
        assertEquals("they", engine.suggest("they", mapOf("theyre" to 9)).first())
    }

    @Test
    fun `names and contractions keep their spelling`() {
        val e = SuggestionEngine(listOf("I", "don't", "done", "John", "join", "I'm"))
        assertEquals(listOf("don't", "done"), e.suggest("do", emptyMap()))
        assertEquals(listOf("don't"), e.suggest("don'", emptyMap()))
        assertEquals(listOf("John", "join"), e.suggest("jo", emptyMap()))
        assertEquals(listOf("I", "I'm"), e.suggest("i", emptyMap()))
        assertEquals(listOf("Don't", "Done"), e.suggest("Do", emptyMap()))
    }

    @Test
    fun `offensive words are left out unless typed before or allowed`() {
        val e = SuggestionEngine(listOf("ass", "assist", "assume", "asset"), offensive = setOf("ass"))
        assertEquals(listOf("assist", "assume", "asset"), e.suggest("as", emptyMap()))
        assertEquals(listOf("assist", "assume", "asset"), e.suggest("ass", emptyMap()))
        assertEquals("ass", e.suggest("as", mapOf("ass" to 1)).first())
        assertEquals("ass", e.suggest("as", emptyMap(), allowOffensive = true).first())
    }

    @Test
    fun `precomputed short prefixes give the same results as a full scan`() {
        val list = File("src/main/assets/dictionary/en.txt").readLines().filter { it.isNotBlank() }
        val offensive = File("src/main/assets/dictionary/en_offensive.txt").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }.toSet()
        val e = SuggestionEngine(list, offensive)
        val firstRank = HashMap<String, Int>()
        val spelling = HashMap<String, String>()
        list.forEachIndexed { i, w -> if (firstRank.putIfAbsent(w.lowercase(), i) == null) spelling[w.lowercase()] = w }
        val learned = mapOf("zebra" to 2, "qwerty" to 1)
        for (a in 'a'..'z') for (prefix in listOf("$a") + ('a'..'z').map { "$a$it" }) {
            val expected = firstRank.keys
                .filter { it.startsWith(prefix) && (it !in offensive || (learned[it] ?: 0) > 0) }
                .plus(learned.keys.filter { it.startsWith(prefix) && it !in firstRank })
                .sortedWith(
                    compareByDescending<String> { it == prefix }
                        .thenByDescending { learned[it] ?: 0 }
                        .thenBy { firstRank[it] ?: Int.MAX_VALUE }
                        .thenBy { it },
                )
                .take(3).map { spelling[it] ?: it }
            assertEquals("prefix $prefix", expected, e.suggest(prefix, learned))
        }
    }
}

class UnigramStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun store(): UnigramStore = UnigramStore(File(tempFolder.root, "unigrams.json"))

    @Test
    fun `learn increments and persists`() {
        val s = store()
        s.learn("Hello")
        s.learn("hello")
        assertEquals(2, store().snapshot()["hello"])
    }

    @Test
    fun `short and non-letter words are ignored`() {
        val s = store()
        s.learn("a")
        s.learn("ok1")
        s.learn("hi!")
        assertTrue(s.snapshot().isEmpty())
        s.learn("ok")
        assertEquals(1, s.snapshot()["ok"])
    }

    @Test
    fun `learned counts reach the file after flush`() {
        val file = File(tempFolder.root, "flushed.json")
        val s = UnigramStore(file)
        s.learn("keyboard")
        s.learn("keyboard")
        s.flush()
        assertEquals(2, UnigramStore.parseObject(file.readText())["keyboard"])
    }

    @Test
    fun `overflow drops lowest count then alphabetical`() {
        val file = File(tempFolder.root, "full.json")
        val seed = (1..UnigramStore.MAX_ENTRIES - 1).associate { "w${it.toString().padStart(4, '0')}" to 2 } +
            mapOf("aaaa" to 1)
        file.writeText(UnigramStore.encodeObject(seed))
        val s = UnigramStore(file)
        val after = s.learn("freshword")
        assertEquals(UnigramStore.MAX_ENTRIES, after.size)
        assertFalse(after.containsKey("aaaa"))
        assertEquals(1, after["freshword"])
    }
}
