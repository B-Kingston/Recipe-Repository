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
 * speech recogniser expects. Decoding streams into one preallocated output
 * buffer and stops at [MAX_MEDIA_SECONDS], so a long post never costs more
 * than the server's five-minute analysis cap.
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
                val sink = AudioSink()
                if (format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_RAW) {
                    readRaw(extractor, format, sink)
                } else {
                    decodeCodec(extractor, format, sink)
                }
                val decoded = sink.finish()
                if (decoded.isEmpty()) {
                    warnings += AUDIO_UNREADABLE
                    return@withContext FloatArray(0)
                }
                decoded
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                warnings += AUDIO_UNREADABLE
                FloatArray(0)
            } finally {
                extractor.release()
            }
        }

    /**
     * One preallocated destination plus the lazily created resampler. The
     * container rate can be wrong (HE-AAC with SBR reports 22.05 kHz and
     * outputs 44.1 kHz), so the resampler follows the decoder's output format
     * and restarts if that format changes mid-stream. [usedUs] is one
     * track-wide budget across those segments, so no sequence of format
     * changes can overflow the destination. Only kept frames use it: priming
     * samples are dropped first, and each segment is folded in rounded up.
     */
    internal class AudioSink {
        private val out = FloatArray(TARGET_RATE * MAX_MEDIA_SECONDS.toInt() + TARGET_RATE)
        private var resampler: StreamingResampler? = null
        private var completed = 0
        private var rate = 0
        private var channels = 0
        private var usedUs = 0L
        private var segmentFrames = 0L

        fun format(rate: Int, channels: Int) {
            if (rate <= 0 || channels <= 0) return
            if (rate == this.rate && channels == this.channels) return
            finishSegment()
            this.rate = rate
            this.channels = channels
        }

        /** [sampleCount] interleaved floats; the PTS is the buffer's start. */
        fun push(interleaved: FloatArray, sampleCount: Int, presentationTimeUs: Long? = null) {
            if (sampleCount <= 0 || rate <= 0 || channels <= 0) return
            val wholeFrames = sampleCount / channels
            if (wholeFrames <= 0) return
            // AAC encoders prepend priming samples stamped with a negative PTS.
            // Dropping them mirrors ffmpeg's edit-list handling, so the
            // transcript starts on the first real sample.
            val skipped = if (presentationTimeUs != null && presentationTimeUs < 0) {
                val priming = ((-presentationTimeUs * rate + 999_999) / 1_000_000)
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
                minOf(wholeFrames, priming)
            } else {
                0
            }
            val available = wholeFrames - skipped
            if (available <= 0) return
            val remainingUs = (CAP_US - usedUs).coerceAtLeast(0)
            val budgetFrames = ((remainingUs * rate + 999_999) / 1_000_000 - segmentFrames)
                .coerceAtLeast(0)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
            var kept = minOf(available, budgetFrames)
            if (presentationTimeUs != null) {
                if (presentationTimeUs >= CAP_US) {
                    kept = 0
                } else if (presentationTimeUs > 0) {
                    val remainingToCapUs = CAP_US - presentationTimeUs
                    val beforeCap = ((remainingToCapUs * rate + 999_999) / 1_000_000)
                        .coerceAtMost(Int.MAX_VALUE.toLong())
                        .toInt()
                    kept = minOf(kept, beforeCap)
                }
            }
            if (kept <= 0) return
            segmentFrames += kept
            val active = resampler ?: StreamingResampler(rate, TARGET_RATE, out, completed).also {
                resampler = it
            }
            val mono = when {
                channels == 1 && skipped == 0 -> interleaved
                channels == 1 -> interleaved.copyOfRange(skipped, skipped + kept)
                else -> {
                    val source = if (skipped == 0) {
                        interleaved
                    } else {
                        interleaved.copyOfRange(skipped * channels, (skipped + kept) * channels)
                    }
                    FloatArray(kept).also { downmixInto(source, kept, channels, it) }
                }
            }
            active.push(mono, kept)
        }

        fun finish(): FloatArray {
            finishSegment()
            return if (completed == 0) FloatArray(0) else out.copyOf(completed)
        }

        private fun finishSegment() {
            if (rate > 0 && segmentFrames > 0) {
                usedUs += (segmentFrames * 1_000_000L + rate - 1) / rate
                segmentFrames = 0
            }
            val active = resampler ?: return
            active.finish()
            completed = active.written
            resampler = null
        }
    }

    private suspend fun readRaw(extractor: MediaExtractor, format: MediaFormat, sink: AudioSink) {
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val encoding = format.pcmEncoding()
        sink.format(sampleRate, channels)
        val capFrames = MAX_MEDIA_SECONDS.toInt() * sampleRate
        var framesRead = 0
        val buffer = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
        while (framesRead < capFrames) {
            currentCoroutineContext().ensureActive()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            buffer.position(0)
            buffer.limit(size)
            val floats = pcmToFloats(buffer, size, encoding)
            val frames = floats.size / channels
            if (frames > 0) {
                val use = minOf(frames, capFrames - framesRead)
                sink.push(floats, use * channels)
                framesRead += use
            }
            extractor.advance()
        }
    }

    private suspend fun decodeCodec(extractor: MediaExtractor, format: MediaFormat, sink: AudioSink) {
        val mime = format.getString(MediaFormat.KEY_MIME) ?: return
        val codec = MediaCodec.createDecoderByType(mime)
        var encoding = format.pcmEncoding()
        var started = false
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            started = true
            sink.format(
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
            )
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val sampleTime = extractor.sampleTime
                        if (sampleTime >= CAP_US) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val buffer = codec.getInputBuffer(index)
                            val size = if (buffer == null) -1 else extractor.readSampleData(buffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(index, 0, size, sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                when (val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val output = codec.outputFormat
                        sink.format(
                            output.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                            output.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                        )
                        encoding = output.pcmEncoding()
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (index >= 0) {
                        val buffer = codec.getOutputBuffer(index)
                        if (buffer != null && info.size > 0 && info.presentationTimeUs < CAP_US) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val floats = pcmToFloats(buffer, info.size, encoding)
                            sink.push(floats, floats.size, info.presentationTimeUs)
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        } finally {
            // A codec that errored throws from stop(); release must still run,
            // or the device runs out of codec instances.
            try {
                if (started) codec.stop()
            } catch (_: IllegalStateException) {
            } finally {
                codec.release()
            }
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

    private fun MediaFormat.pcmEncoding(): Int =
        if (containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }

    private companion object {
        const val TARGET_RATE = 16_000
        const val TIMEOUT_US = 10_000L
        const val CAP_US = MAX_MEDIA_SECONDS * 1_000_000L
        const val AUDIO_UNREADABLE = "The local audio track could not be extracted."
    }
}
