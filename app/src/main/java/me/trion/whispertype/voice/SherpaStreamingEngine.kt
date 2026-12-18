package me.trion.whispertype.voice

import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/**
 * sherpa-onnx streaming transducer (e.g. Nemotron Speech Streaming). Decodes
 * audio as it arrives; [LiveTranscriber] drives it from the microphone.
 * [transcribe] keeps the batch [AsrEngine] contract for whole recordings.
 */
class SherpaStreamingEngine(
    encoderPath: String,
    decoderPath: String,
    joinerPath: String,
    tokensPath: String,
    numThreads: Int = 2,
) : AsrEngine {
    private val recognizer = OnlineRecognizer(
        null,
        OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = encoderPath,
                    decoder = decoderPath,
                    joiner = joinerPath,
                ),
                tokens = tokensPath,
                // Measured on Tensor G2: 2 threads is fastest; 4 lands on the
                // little cores and is ~2x slower at ~3x the CPU time.
                numThreads = numThreads,
                provider = "cpu",
            ),
            endpointConfig = EndpointConfig(
                // Nothing said yet: give up on the utterance after a long silence.
                rule1 = EndpointRule(false, 2.4f, 0f),
                // After speech, a ~1 s pause ends the phrase and locks its text in.
                rule2 = EndpointRule(true, 1.0f, 0f),
                // Very long phrases are cut so locked-in text keeps coming.
                rule3 = EndpointRule(false, 0f, 20f),
            ),
            enableEndpoint = true,
        ),
    )

    fun createStream(): OnlineStream = recognizer.createStream()

    /** Feeds [samples] and decodes everything that is ready; returns the current phrase text. */
    fun accept(stream: OnlineStream, samples: FloatArray): String {
        stream.acceptWaveform(samples, SAMPLE_RATE)
        while (recognizer.isReady(stream)) recognizer.decode(stream)
        return recognizer.getResult(stream).text
    }

    fun isEndpoint(stream: OnlineStream): Boolean = recognizer.isEndpoint(stream)

    fun reset(stream: OnlineStream) = recognizer.reset(stream)

    /** Flushes the stream's last chunk (a short silent tail lets the final word decode). */
    fun finish(stream: OnlineStream): String {
        stream.acceptWaveform(FloatArray(TAIL_PADDING_SAMPLES), SAMPLE_RATE)
        stream.inputFinished()
        while (recognizer.isReady(stream)) recognizer.decode(stream)
        return recognizer.getResult(stream).text
    }

    override fun transcribe(samples: FloatArray, sampleRate: Int): String {
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, sampleRate)
            formatTranscript(finish(stream))
        } finally {
            stream.release()
        }
    }

    override fun release() = recognizer.release()

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val TAIL_PADDING_SAMPLES = SAMPLE_RATE * 8 / 10
    }
}
