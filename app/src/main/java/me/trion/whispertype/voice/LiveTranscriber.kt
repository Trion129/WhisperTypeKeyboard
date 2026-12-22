package me.trion.whispertype.voice

import android.util.Log
import com.k2fsa.sherpa.onnx.OnlineStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Live dictation session: microphone PCM goes in on the recorder thread, text
 * comes out as the user speaks. [onText] gets the current phrase while it is
 * still changing (final = false) and once more when a pause locks it in
 * (final = true). All decoding runs on one background thread; the first chunk
 * waits for the model if it is still loading, then catches up.
 */
class LiveTranscriber(
    private val asr: LocalAsrEngine,
    private val onText: (text: String, final: Boolean) -> Unit,
    /** The model is loaded and decoding has started (it may have been loading). */
    private val onReady: () -> Unit,
    private val onError: (String) -> Unit,
    private val onFinished: () -> Unit,
) {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "WhisperType-Live").apply { priority = Thread.MAX_PRIORITY } }
    @Volatile private var cancelled = false
    @Volatile private var failed = false
    private var stream: OnlineStream? = null
    private var engine: SherpaStreamingEngine? = null
    private var lastText = ""

    /** Called on the recorder thread; [pcm] is reused by the caller, so it is copied. */
    fun accept(pcm: ByteArray, length: Int) {
        if (cancelled || failed) return
        val samples = FloatArray(length / 2) { i ->
            val lo = pcm[i * 2].toInt() and 0xFF
            val hi = pcm[i * 2 + 1].toInt()
            ((hi shl 8) or lo).toShort() / 32768f
        }
        worker.execute { decode(samples) }
    }

    /** Stop listening: decode what is left and lock in the last phrase. */
    fun finish() {
        worker.execute {
            if (!cancelled && !failed) {
                runEngine { engine, stream ->
                    val text = engine.finish(stream).trim()
                    if (text.isNotEmpty() || lastText.isNotEmpty()) onText(text, true)
                }
            }
            releaseStream()
            onFinished()
        }
        worker.shutdown()
    }

    /** Abandon the session; nothing more is reported. */
    fun cancel() {
        cancelled = true
        worker.execute { releaseStream() }
        worker.shutdown()
    }

    fun awaitIdle(timeoutMs: Long) {
        worker.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)
    }

    private fun decode(samples: FloatArray) {
        if (cancelled || failed) return
        runEngine { engine, stream ->
            val text = engine.accept(stream, samples).trim()
            if (engine.isEndpoint(stream)) {
                if (text.isNotEmpty()) onText(text, true)
                lastText = ""
                engine.reset(stream)
            } else if (text != lastText) {
                lastText = text
                onText(text, false)
            }
        }
    }

    /** Uses the engine under its lock; a swapped or released model ends the session. */
    private fun runEngine(block: (SherpaStreamingEngine, OnlineStream) -> Unit) {
        try {
            if (engine != null) {
                // Running session: skip the model lookup on every chunk; just make
                // sure the model it started with is still the loaded one.
                val ran = asr.withLoadedStreamingEngine { current ->
                    if (current !== engine) return@withLoadedStreamingEngine false
                    val active = stream ?: current.createStream().also { stream = it }
                    if (!cancelled) block(current, active)
                    true
                }
                if (ran != true) {
                    stream = null
                    fail("Speech model changed")
                }
                return
            }
            asr.withStreamingEngine(onError = ::fail) { current ->
                if (engine != null && engine !== current) {
                    // The model was reloaded under us; the old stream belongs to it.
                    stream = null
                    fail("Speech model changed")
                    return@withStreamingEngine
                }
                if (engine == null) onReady()
                engine = current
                val active = stream ?: current.createStream().also { stream = it }
                if (!cancelled) block(current, active)
            } ?: if (!failed) fail("Live dictation needs a streaming model") else Unit
        } catch (e: Exception) {
            Log.e(TAG, "Live decoding failed", e)
            fail(e.message ?: "Live dictation failed")
        }
    }

    private fun fail(message: String) {
        if (failed || cancelled) return
        failed = true
        onError(message)
    }

    private fun releaseStream() {
        val s = stream ?: return
        stream = null
        // Release only while the engine that created it is still loaded.
        if (asr.loadedStreamingEngine() === engine) runCatching { s.release() }
    }

    private companion object {
        const val TAG = "WhisperType"
    }
}
