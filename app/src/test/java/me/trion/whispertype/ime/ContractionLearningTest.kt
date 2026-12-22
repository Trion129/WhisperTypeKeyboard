package me.trion.whispertype.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ContractionLearningTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `typing a contraction learns no fragment of it`() {
        val store = UnigramStore(java.io.File(tmp.root, "unigrams.json"))
        for (before in listOf("I don't", "it doesn't", "I can\u2019t")) {
            store.learn(TypingRules.wordToLearn(before))
        }
        val counts = store.snapshot()
        assertFalse(counts.containsKey("don"))
        assertFalse(counts.containsKey("doesn"))
        assertFalse(counts.containsKey("can"))
    }

    @Test
    fun `plain words are learned`() {
        val store = UnigramStore(java.io.File(tmp.root, "unigrams.json"))
        store.learn(TypingRules.wordToLearn("it does"))
        store.learn(TypingRules.wordToLearn("the dogs'"))
        assertEquals(1, store.snapshot()["does"])
        assertEquals(1, store.snapshot()["dogs"])
    }
}
