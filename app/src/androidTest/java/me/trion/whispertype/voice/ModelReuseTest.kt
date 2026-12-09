package me.trion.whispertype.voice

import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import me.trion.whispertype.util.Prefs
import org.junit.Assert.assertSame
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * On-device regression check: a loaded model must survive between
 * transcriptions (one per recorded segment) and the keyboard's
 * isModelReady() checks, instead of being unloaded and reloaded each time.
 *
 * Uses Whisper Tiny EN (downloaded once if missing) and a 16 kHz WAV at
 * files/clips/test.wav; skips when the clip is absent.
 */
@RunWith(AndroidJUnit4::class)
class ModelReuseTest {

    @Test
    fun loadedModelSurvivesTranscriptionsAndReadyChecks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val clip = File(context.filesDir, "clips/test.wav")
        assumeTrue("No test clip at $clip", clip.isFile)

        val prefs = Prefs(context)
        val previousModel = prefs.activeModelId
        val downloader = ModelDownloader(context)
        if (!downloader.isInstalled(MODEL)) {
            val result = runBlocking { downloader.download(MODEL) { _, _ -> } }
            assumeTrue("Could not download $MODEL: $result", downloader.isInstalled(MODEL))
        }
        prefs.activeModelId = MODEL
        val asr = LocalAsrEngine(context)
        val engineField = LocalAsrEngine::class.java.getDeclaredField("engine").apply { isAccessible = true }
        try {
            val t1 = SystemClock.elapsedRealtime()
            val first = asr.transcribeWav(clip)
            val engineAfterFirst = engineField.get(asr)
            val t2 = SystemClock.elapsedRealtime()

            asr.isModelReady() // what the keyboard calls when it opens / the mic is tapped

            val second = asr.transcribeWav(clip)
            val engineAfterSecond = engineField.get(asr)
            val t3 = SystemClock.elapsedRealtime()

            report(
                "first transcription ${t2 - t1} ms (includes the initial load), " +
                    "second ${t3 - t2} ms; same engine object: ${engineAfterFirst === engineAfterSecond}; " +
                    "texts: $first | $second"
            )
            assertSame("The model was unloaded and reloaded between transcriptions", engineAfterFirst, engineAfterSecond)
        } finally {
            asr.release()
            prefs.activeModelId = previousModel
        }
    }

    private fun report(line: String) {
        android.util.Log.i("ModelReuseTest", line)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "$line\n") })
    }

    private companion object {
        const val MODEL = "tiny.en"
    }
}
