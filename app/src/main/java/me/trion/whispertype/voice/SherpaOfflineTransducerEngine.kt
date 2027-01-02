package me.trion.whispertype.voice

import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CPU greedy decoder for sherpa-onnx offline transducer exports
 * (e.g. Telegram TinyASR Zipformer).
 */
class SherpaOfflineTransducerEngine(
    encoderPath: String,
    decoderPath: String,
    joinerPath: String,
    tokensPath: String,
    numThreads: Int = 2,
) : AsrEngine {
    private val released = AtomicBoolean(false)
    private val recognizer = OfflineRecognizer(
        assetManager = null,
        config = recognizerConfig(encoderPath, decoderPath, joinerPath, tokensPath, numThreads),
    )

    override fun transcribe(samples: FloatArray, sampleRate: Int): String {
        if (samples.isEmpty() || sampleRate <= 0) return ""
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, sampleRate)
            recognizer.decode(stream)
            return formatTranscript(recognizer.getResult(stream).text)
        } finally {
            stream.release()
        }
    }

    override fun release() {
        if (released.compareAndSet(false, true)) {
            recognizer.release()
        }
    }

    companion object {
        internal fun recognizerConfig(
            encoderPath: String,
            decoderPath: String,
            joinerPath: String,
            tokensPath: String,
            numThreads: Int = 2,
        ) = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = encoderPath,
                    decoder = decoderPath,
                    joiner = joinerPath,
                ),
                tokens = tokensPath,
                numThreads = numThreads,
                provider = "cpu",
                // Must be explicit: sherpa-onnx up to v2.0.4 does not know the "tiny_asr"
                // type in the model metadata and exits the process when left to detect it.
                modelType = "transducer",
            ),
            decodingMethod = "greedy_search",
        )
    }
}
