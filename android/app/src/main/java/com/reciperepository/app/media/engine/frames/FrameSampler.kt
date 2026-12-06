package com.reciperepository.app.media.engine.frames

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.reciperepository.app.media.evidence.MAX_MEDIA_SECONDS
import com.reciperepository.app.media.evidence.FrameSignal
import com.reciperepository.app.media.evidence.OCR_FRAME_WIDTH
import com.reciperepository.app.media.evidence.OCR_SCAN_HZ
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Samples a video's luma-change timeline at [OCR_SCAN_HZ] and hands single
 * frames to the OCR planner on demand.
 *
 * The server measures YDIF on the 768 px grayscale screenshots it also writes
 * to disk. Here frames are not retained: the sampling pass measures a
 * quarter-width luma copy, and the full-width frame is decoded only when the
 * planner asks for one. The signal is the same mean absolute luma difference;
 * it is just measured on fewer pixels. Because no frame files accumulate,
 * there is no frame-set budget to enforce; at most one bitmap is alive at once.
 */
class FrameSampler(private val video: File) : Closeable {

    private val retriever = MediaMetadataRetriever().apply {
        setDataSource(video.absolutePath)
    }
    private val displayWidth: Int
    private val displayHeight: Int
    private val durationSeconds: Double?

    init {
        val width = retriever.intMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: 0
        val height = retriever.intMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: 0
        val rotation = retriever.intMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
        val quarterTurn = rotation == 90 || rotation == 270
        displayWidth = if (quarterTurn) height else width
        displayHeight = if (quarterTurn) width else height
        durationSeconds = retriever.intMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.takeIf { it > 0 }
            ?.let { it / 1000.0 }
        if (displayWidth <= 0 || displayHeight <= 0) {
            retriever.release()
            throw IOException("The video has no readable frames.")
        }
    }

    /** Samples the change timeline, capped at [MAX_MEDIA_SECONDS]. */
    suspend fun sample(warnings: MutableList<String>): List<FrameSignal> = withContext(Dispatchers.IO) {
        val analysisHeight = (displayHeight * SIGNAL_WIDTH.toDouble() / displayWidth)
            .roundToInt()
            .coerceAtLeast(2)
        val end = minOf(durationSeconds ?: MAX_MEDIA_SECONDS.toDouble(), MAX_MEDIA_SECONDS.toDouble())
        val signals = mutableListOf<FrameSignal>()
        var previous: IntArray? = null
        var index = 0
        var consecutiveMisses = 0
        while (true) {
            ensureActive()
            val seconds = index * (1.0 / OCR_SCAN_HZ)
            if (seconds >= end) break
            val bitmap = retriever.getScaledFrameAtTime(
                (seconds * 1_000_000).toLong(),
                MediaMetadataRetriever.OPTION_CLOSEST,
                SIGNAL_WIDTH,
                analysisHeight,
            )
            if (bitmap != null) {
                consecutiveMisses = 0
                val luma = lumaGrid(bitmap)
                bitmap.recycle()
                val difference = previous?.let { meanAbsoluteDifference(it, luma) } ?: 0.0
                signals += FrameSignal(seconds, difference)
                previous = luma
            } else if (++consecutiveMisses >= MAX_CONSECUTIVE_MISSES) {
                // Without a container duration, running off the end is how
                // sampling learns the clip is over.
                break
            }
            index++
        }
        if (signals.isEmpty()) {
            warnings += "Video frames could not be extracted for OCR."
        }
        signals
    }

    /**
     * One frame at [seconds], [width] pixels wide. The caller owns the bitmap.
     * Returns null when the retriever cannot read that position.
     */
    suspend fun frameAt(seconds: Double, width: Int = OCR_FRAME_WIDTH): Bitmap? =
        withContext(Dispatchers.IO) {
            val height = (displayHeight * width.toDouble() / displayWidth).roundToInt().coerceAtLeast(1)
            retriever.getScaledFrameAtTime(
                (seconds * 1_000_000).toLong(),
                MediaMetadataRetriever.OPTION_CLOSEST,
                width,
                height,
            )
        }

    override fun close() {
        retriever.release()
    }

    private fun lumaGrid(bitmap: Bitmap): IntArray {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return IntArray(pixels.size) { index ->
            val pixel = pixels[index]
            val red = (pixel shr 16) and 0xFF
            val green = (pixel shr 8) and 0xFF
            val blue = pixel and 0xFF
            (299 * red + 587 * green + 114 * blue) / 1000
        }
    }

    private fun meanAbsoluteDifference(first: IntArray, second: IntArray): Double {
        val count = minOf(first.size, second.size)
        if (count == 0) return 0.0
        var total = 0L
        for (index in 0 until count) total += abs(first[index] - second[index])
        return total.toDouble() / count
    }

    private fun MediaMetadataRetriever.intMetadata(key: Int): Int? =
        extractMetadata(key)?.toIntOrNull()

    private companion object {
        /** YDIF is a relative change score, so a small luma copy is enough. */
        const val SIGNAL_WIDTH = 192
        const val MAX_CONSECUTIVE_MISSES = 4
    }
}
