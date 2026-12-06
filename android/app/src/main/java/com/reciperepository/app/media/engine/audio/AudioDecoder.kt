package com.reciperepository.app.media.engine.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.reciperepository.app.media.evidence.MAX_MEDIA_SECONDS
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Decodes a social video's audio track to the 16 kHz mono float samples the
 * speech recogniser expects. Decoding stops at [MAX_MEDIA_SECONDS], so a long
 * post never costs more than the server's five-minute analysis cap.
 */
class AudioDecoder {

    suspend fun decode(file: File, warnings: MutableList<String>): FloatArray =
        withContext(Dispatchers.IO) {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.absolutePath)
                val track = (0 until extractor.trackCount).firstOrNull { index ->
                    extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                        ?.startsWith("audio/") == true
                }
                if (track == null) {
                    warnings += AUDIO_UNREADABLE
                    return@withContext FloatArray(0)
                }
                val format = extractor.getTrackFormat(track)
                extractor.selectTrack(track)
                val decoded = if (format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_RAW) {
                    readRaw(extractor, format)
                } else {
                    decodeCodec(extractor, format)
                }
                if (decoded.samples.isEmpty()) {
                    warnings += AUDIO_UNREADABLE
                    return@withContext FloatArray(0)
                }
                val frameCap = MAX_MEDIA_SECONDS.toInt() * decoded.sampleRate
                val capped = if (decoded.samples.size > frameCap * decoded.channels) {
                    decoded.samples.copyOf(frameCap * decoded.channels)
                } else {
                    decoded.samples
                }
                resampleMono(downmixToMono(capped, decoded.channels), decoded.sampleRate, TARGET_RATE)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                warnings += AUDIO_UNREADABLE
                FloatArray(0)
            } finally {
                extractor.release()
            }
        }

    private class Decoded(val samples: FloatArray, val sampleRate: Int, val channels: Int)

    private suspend fun readRaw(extractor: MediaExtractor, format: MediaFormat): Decoded {
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val encoding = format.pcmEncoding()
        val chunks = mutableListOf<FloatArray>()
        val buffer = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
        while (true) {
            currentCoroutineContext().ensureActive()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            buffer.position(0)
            buffer.limit(size)
            chunks += pcmToFloats(buffer, size, encoding)
            extractor.advance()
        }
        return Decoded(concatenate(chunks), sampleRate, channels)
    }

    private suspend fun decodeCodec(extractor: MediaExtractor, format: MediaFormat): Decoded {
        val mime = format.getString(MediaFormat.KEY_MIME) ?: return Decoded(FloatArray(0), 0, 1)
        val codec = MediaCodec.createDecoderByType(mime)
        var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var encoding = format.pcmEncoding()
        var started = false
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            started = true
            val info = MediaCodec.BufferInfo()
            val chunks = mutableListOf<FloatArray>()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)
                        val size = if (buffer == null) -1 else extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                when (val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val output = codec.outputFormat
                        sampleRate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        encoding = output.pcmEncoding()
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (index >= 0) {
                        val buffer = codec.getOutputBuffer(index)
                        if (buffer != null && info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            chunks += pcmToFloats(buffer, info.size, encoding)
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            return Decoded(concatenate(chunks), sampleRate, channels)
        } finally {
            if (started) codec.stop()
            codec.release()
        }
    }

    /** PCM bytes as interleaved floats in the range the recogniser expects. */
    private fun pcmToFloats(buffer: ByteBuffer, byteCount: Int, encoding: Int): FloatArray {
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        return when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floats = FloatArray(byteCount / 4)
                buffer.asFloatBuffer().get(floats)
                floats
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val floats = FloatArray(byteCount)
                for (index in floats.indices) floats[index] = ((buffer.get().toInt() and 0xFF) - 128) / 128f
                floats
            }
            else -> {
                val floats = FloatArray(byteCount / 2)
                for (index in floats.indices) floats[index] = buffer.getShort() / 32768f
                floats
            }
        }
    }

    private fun concatenate(chunks: List<FloatArray>): FloatArray {
        val total = chunks.sumOf { it.size }
        val samples = FloatArray(total)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(samples, offset)
            offset += chunk.size
        }
        return samples
    }

    private fun MediaFormat.pcmEncoding(): Int =
        if (containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }

    private companion object {
        const val TARGET_RATE = 16_000
        const val TIMEOUT_US = 10_000L
        const val AUDIO_UNREADABLE = "The local audio track could not be extracted."
    }
}
