package me.trion.whispertype.voice

import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Opt-in on-device benchmark for streaming (live) transcription models.
 *
 * Copy sherpa-onnx streaming transducer packs into the debug app's files/bench/<model dir>/
 * (e.g. `adb shell "cat x | run-as <app id> sh -c 'cat > files/bench/...'"`): encoder/decoder/joiner
 * *.onnx, tokens.txt, test_wavs/<n>.wav) and run this class. It feeds the audio
 * in 100 ms pieces like a live microphone and reports, per model / provider /
 * thread count: real-time factor, the worst lag behind speech, process CPU time
 * (an energy proxy) and the transcript. Skips when no packs are present.
 */
@RunWith(AndroidJUnit4::class)
class StreamingBenchmarkTest {

    @Test
    fun benchmarkStreamingModels() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val roots = listOfNotNull(File(context.filesDir, "bench"), context.getExternalFilesDir(null)?.let { File(it, "bench") })
        val models = roots.flatMap { root -> root.listFiles()?.filter { it.isDirectory && encoderIn(it) != null }.orEmpty() }
            .sortedBy { it.name }
        assumeTrue("No streaming model packs under $roots", models.isNotEmpty())

        val args = InstrumentationRegistry.getArguments()
        val providers = (args.getString("providers") ?: "cpu,xnnpack").split(',')
        val threads = (args.getString("threads") ?: "2,4").split(',').map { it.trim().toInt() }

        for (model in models) {
            val wavs = File(model, "test_wavs").listFiles()
                ?.filter { it.extension == "wav" && !it.name.startsWith("8k") }
                ?.sortedBy { it.name }
                .orEmpty()
            for (provider in providers) {
                for (n in threads) {
                    runCatching { run(model, wavs, provider.trim(), n) }
                        .onFailure { report("${model.name} provider=$provider threads=$n FAILED: ${it.message}") }
                }
            }
        }
    }

    private fun run(model: File, wavs: List<File>, provider: String, threads: Int) {
        val loadStart = SystemClock.elapsedRealtime()
        val recognizer = OnlineRecognizer(
            null,
            OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = encoderIn(model)!!.path,
                        decoder = pick(model, "decoder")!!.path,
                        joiner = pick(model, "joiner")!!.path,
                    ),
                    tokens = File(model, "tokens.txt").path,
                    numThreads = threads,
                    provider = provider,
                ),
                endpointConfig = EndpointConfig(),
                enableEndpoint = false,
            ),
        )
        val loadMs = SystemClock.elapsedRealtime() - loadStart
        try {
            for (wav in wavs) {
                val samples = readPcm16Mono(wav)
                val audioMs = samples.size * 1000L / SAMPLE_RATE
                val stream = recognizer.createStream()
                val chunk = SAMPLE_RATE / 10
                var worstLagMs = 0L
                val cpuStart = Process.getElapsedCpuTime()
                val wallStart = SystemClock.elapsedRealtime()
                var offset = 0
                while (offset < samples.size) {
                    val end = minOf(samples.size, offset + chunk)
                    stream.acceptWaveform(samples.copyOfRange(offset, end), SAMPLE_RATE)
                    val t = SystemClock.elapsedRealtime()
                    while (recognizer.isReady(stream)) recognizer.decode(stream)
                    worstLagMs = maxOf(worstLagMs, SystemClock.elapsedRealtime() - t)
                    offset = end
                }
                stream.inputFinished()
                val tailStart = SystemClock.elapsedRealtime()
                while (recognizer.isReady(stream)) recognizer.decode(stream)
                val tailMs = SystemClock.elapsedRealtime() - tailStart
                val wallMs = SystemClock.elapsedRealtime() - wallStart
                val cpuMs = Process.getElapsedCpuTime() - cpuStart
                val text = recognizer.getResult(stream).text.trim()
                stream.release()
                report(
                    "${model.name} provider=$provider threads=$threads wav=${wav.name} " +
                        "audio=${audioMs}ms compute=${wallMs}ms rtf=${"%.3f".format(wallMs.toFloat() / audioMs)} " +
                        "worstChunk=${worstLagMs}ms finalTail=${tailMs}ms cpu=${cpuMs}ms load=${loadMs}ms text=\"$text\""
                )
            }
        } finally {
            recognizer.release()
        }
    }

    private fun encoderIn(dir: File) = pick(dir, "encoder")

    private fun pick(dir: File, prefix: String): File? =
        dir.listFiles()?.filter { it.name.startsWith(prefix) && it.name.endsWith(".onnx") }
            ?.minByOrNull { if (it.name.contains("int8")) 0 else 1 }

    private fun report(line: String) {
        Log.i(TAG, line)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "$line\n") })
    }

    /** Reads a canonical 16 kHz, 16-bit mono WAV (the sherpa-onnx test clips). */
    private fun readPcm16Mono(file: File): FloatArray {
        val bytes = file.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = buf.getInt(pos + 4)
            if (id == "data") {
                val count = size / 2
                return FloatArray(count) { buf.getShort(pos + 8 + it * 2) / 32768f }
            }
            pos += 8 + size + (size and 1)
        }
        error("No data chunk in ${file.name}")
    }

    private companion object {
        const val TAG = "SttBench"
        const val SAMPLE_RATE = 16_000
    }
}
