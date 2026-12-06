package com.reciperepository.app.media.engine.stt

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.reciperepository.app.media.evidence.TranscriptSegment
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * sherpa-onnx speech recognition with Silero VAD segmentation. The VAD cuts
 * the audio at pauses and each speech segment is decoded once, which gives
 * the cleaner timed segments similar to the server's Whisper output.
 */
class SherpaSpeechToText(
    private val model: SttModel,
    private val modelDir: File,
    private val vadModel: File,
    nativeLibraryDir: File? = null,
    private val threadCount: Int = 2,
) : SpeechToText {

    private val vad: Vad
    private val recognizer: OfflineRecognizer

    init {
        // Must happen before the OfflineRecognizer/Vad classes are loaded:
        // their companions call System.loadLibrary on class initialisation.
        NativeLibraries.load(nativeLibraryDir)
        vad = Vad(config = vadConfig())
        recognizer = try {
            OfflineRecognizer(config = recognizerConfig())
        } catch (error: Throwable) {
            vad.release()
            throw error
        }
    }

    override suspend fun transcribe(
        samples: FloatArray,
        warnings: MutableList<String>,
    ): List<TranscriptSegment> = withContext(Dispatchers.Default) {
        val segments = mutableListOf<TranscriptSegment>()
        try {
            var offset = 0
            while (offset < samples.size) {
                ensureActive()
                val chunk = FloatArray(VAD_WINDOW)
                val count = minOf(VAD_WINDOW, samples.size - offset)
                samples.copyInto(chunk, 0, offset, offset + count)
                vad.acceptWaveform(chunk)
                drain(segments)
                offset += count
            }
            vad.flush()
            drain(segments)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            warnings += "Speech transcription was unavailable: ${error.message ?: "sherpa-onnx failed"}"
        }
        segments
    }

    private suspend fun drain(into: MutableList<TranscriptSegment>) {
        while (!vad.empty()) {
            currentCoroutineContext().ensureActive()
            val segment = vad.front()
            vad.pop()
            val start = segment.start / SAMPLE_RATE.toDouble()
            val text = transcribeSegment(segment.samples)
            if (text.isNotEmpty()) {
                into += TranscriptSegment(
                    startSeconds = start,
                    endSeconds = start + segment.samples.size / SAMPLE_RATE.toDouble(),
                    text = text,
                )
            }
        }
    }

    private fun transcribeSegment(samples: FloatArray): String {
        if (samples.isEmpty()) return ""
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim().replace(Whitespace, " ")
        } finally {
            stream.release()
        }
    }

    override fun close() {
        recognizer.release()
        vad.release()
    }

    private fun vadConfig(): VadModelConfig = VadModelConfig(
        sileroVadModelConfig = SileroVadModelConfig(
            model = vadModel.absolutePath,
            threshold = 0.5f,
            minSilenceDuration = 0.5f,
            minSpeechDuration = 0.25f,
            windowSize = VAD_WINDOW,
            // A segment is decoded in one recogniser pass; twenty seconds keeps
            // ordinary sentences whole without unbounded decoder memory.
            maxSpeechDuration = 20f,
        ),
        sampleRate = SAMPLE_RATE,
        numThreads = 1,
    )

    private fun recognizerConfig(): OfflineRecognizerConfig {
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
        )
        val modelConfig = config.modelConfig
        modelConfig.numThreads = threadCount
        when (model) {
            SttModel.Moonshine -> {
                modelConfig.moonshine = OfflineMoonshineModelConfig(
                    preprocessor = path("preprocess.onnx"),
                    encoder = path("encode.int8.onnx"),
                    uncachedDecoder = path("uncached_decode.int8.onnx"),
                    cachedDecoder = path("cached_decode.int8.onnx"),
                )
                modelConfig.tokens = path("tokens.txt")
            }
            SttModel.WhisperSmall -> {
                modelConfig.whisper = OfflineWhisperModelConfig(
                    encoder = path("small-encoder.int8.onnx"),
                    decoder = path("small-decoder.int8.onnx"),
                    // An empty language lets the multilingual model infer it.
                    language = "",
                )
                modelConfig.tokens = path("small-tokens.txt")
                modelConfig.modelType = "whisper"
            }
            SttModel.Parakeet -> {
                modelConfig.transducer = OfflineTransducerModelConfig(
                    encoder = path("encoder.int8.onnx"),
                    decoder = path("decoder.int8.onnx"),
                    joiner = path("joiner.int8.onnx"),
                )
                modelConfig.tokens = path("tokens.txt")
                modelConfig.modelType = "nemo_transducer"
            }
        }
        return config
    }

    private fun path(name: String): String = File(modelDir, name).absolutePath

    private companion object {
        const val SAMPLE_RATE = 16_000

        /** Silero VAD's fixed 512-sample window at 16 kHz. */
        const val VAD_WINDOW = 512
        val Whitespace = Regex("\\s+")
    }
}
