package me.trion.whispertype.ime

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ClipboardStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun store(): ClipboardStore = ClipboardStore(File(tempFolder.root, "clipboard.json"))

    @Test
    fun `missing file is empty`() {
        assertTrue(store().snapshot().isEmpty())
    }

    @Test
    fun `capture prepends newest first`() {
        val s = store()
        s.capture("one", 1)
        s.capture("two", 2)
        assertEquals(listOf("two", "one"), s.snapshot().map { it.text })
    }

    @Test
    fun `blank and oversized and head duplicate are ignored`() {
        val s = store()
        assertEquals(CaptureResult.Ignored, s.capture("   ", 1))
        assertEquals(CaptureResult.Ignored, s.capture("x".repeat(8193), 1))
        assertTrue(s.capture("hello", 1) is CaptureResult.Added)
        assertEquals(CaptureResult.Ignored, s.capture("hello", 2))
        assertEquals(1, s.snapshot().size)
    }

    @Test
    fun `cap is twenty newest`() {
        val s = store()
        repeat(25) { s.capture("item-$it", it.toLong()) }
        val snap = s.snapshot()
        assertEquals(20, snap.size)
        assertEquals("item-24", snap.first().text)
        assertEquals("item-5", snap.last().text)
    }

    @Test
    fun `delete and clear persist`() {
        val s = store()
        s.capture("keep", 1)
        val gone = (s.capture("gone", 2) as CaptureResult.Added).items.first()
        s.delete(gone.id)
        s.delete("missing")
        assertEquals(listOf("keep"), s.snapshot().map { it.text })
        s.clear()
        assertTrue(s.snapshot().isEmpty())
        assertTrue(store().snapshot().isEmpty())
    }

    @Test
    fun `corrupt file yields empty snapshot`() {
        val file = File(tempFolder.root, "clipboard.json")
        file.writeText("not-json")
        assertTrue(ClipboardStore(file).snapshot().isEmpty())
    }

    @Test
    fun `newlines in text survive round trip`() {
        val s = store()
        s.capture("line1\nline2", 1)
        assertEquals("line1\nline2", s.snapshot().single().text)
    }

    @Test
    fun `expired items are dropped and deleted from the file`() {
        val file = File(tempFolder.root, "expiring.json")
        val store = ClipboardStore(file)
        val hour = 3_600_000L
        store.capture("old one-time code 123456", nowMs = 0L)
        store.capture("recent note", nowMs = 2 * hour)
        val fresh = store.snapshot(nowMs = 2 * hour + 1, maxAgeMs = hour)
        assertEquals(listOf("recent note"), fresh.map { it.text })
        // Expired text is gone from disk, not just hidden.
        assertFalse(file.readText().contains("123456"))
        // Without a limit nothing expires.
        assertEquals(1, store.snapshot(nowMs = 100 * hour).size)
    }

    @Test
    fun `capture with a limit purges expired items first`() {
        val store = ClipboardStore(File(tempFolder.root, "purge.json"))
        val hour = 3_600_000L
        store.capture("first", nowMs = 0L)
        store.capture("second", nowMs = 2 * hour, maxAgeMs = hour)
        assertEquals(listOf("second"), store.snapshot().map { it.text })
    }

    @Test
    fun `braces and quotes in text do not wipe the history`() {
        val s = store()
        val texts = listOf(
            "plain",
            "fun main() { println(\"hi\") }",
            "{\"key\": [1, {\"nested\": true}]}",
            "ends with backslash \\",
            "}",
            "\\\"}{\\",
        )
        texts.forEachIndexed { i, t -> s.capture(t, i.toLong()) }
        // A fresh store reads the file back.
        assertEquals(texts.reversed(), store().snapshot().map { it.text })
        // And capturing after that keeps everything.
        store().capture("after", 99)
        assertEquals(listOf("after") + texts.reversed(), store().snapshot().map { it.text })
    }
}
