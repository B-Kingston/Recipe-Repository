package com.reciperepository.app.media.engine.frames

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.reciperepository.app.media.evidence.MAX_MEDIA_SECONDS
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One cropped dish-photo choice, best first when returned by [DishPhotoCandidates]. */
data class ThumbCandidate(val seconds: Long, val score: Float, val jpeg: ByteArray)

/**
 * Chooses up to [MAX_THUMBNAILS] dish-photo candidates with the server's
 * heuristic order (src/thumbs.rs), minus the embedding re-ranking the Android
 * app does not have. A missing thumbnail must never fail the import, so every
 * failure is a warning plus an empty list.
 */
class DishPhotoCandidates {

    suspend fun extract(
        video: File,
        ocrSeconds: List<Long>,
        durationHint: Long?,
        warnings: MutableList<String>,
        analyzedFrames: List<AnalyzedFrame> = emptyList(),
    ): List<ThumbCandidate> = withContext(Dispatchers.IO) {
        val retriever = try {
            MediaMetadataRetriever().apply { setDataSource(video.absolutePath) }
        } catch (error: RuntimeException) {
            warnings += "Thumbnail frame sampling failed: ${error.message ?: "unreadable video"}"
            return@withContext emptyList()
        } catch (error: IOException) {
            warnings += "Thumbnail frame sampling failed: ${error.message ?: "unreadable video"}"
            return@withContext emptyList()
        }
        try {
            extractWith(retriever, ocrSeconds, durationHint, warnings, analyzedFrames)
        } finally {
            retriever.release()
        }
    }

    private suspend fun extractWith(
        retriever: MediaMetadataRetriever,
        ocrSeconds: List<Long>,
        durationHint: Long?,
        warnings: MutableList<String>,
        preparedFrames: List<AnalyzedFrame>,
    ): List<ThumbCandidate> {
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
        if (width == null || height == null || width <= 0 || height <= 0) {
            warnings += "No decodable video frames were found for thumbnails."
            return emptyList()
        }
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
        val quarterTurn = rotation == 90 || rotation == 270
        val displayWidth = if (quarterTurn) height else width
        val displayHeight = if (quarterTurn) width else height
        val analysisHeight = (displayHeight * ANALYSIS_WIDTH.toDouble() / displayWidth)
            .roundToInt()
            .coerceAtLeast(16)
        val duration = durationHint
            ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.let { (it / 1000.0).roundToLong().takeIf { seconds -> seconds > 0 } }
        val end = minOf(duration?.toDouble() ?: MAX_MEDIA_SECONDS.toDouble(), MAX_MEDIA_SECONDS.toDouble())

        val samples = if (preparedFrames.isNotEmpty()) {
            preparedFrames
        } else {
            val scanned = mutableListOf<AnalyzedFrame>()
            var index = 0
            var consecutiveMisses = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val seconds = index / SCAN_HZ
                if (seconds >= end) break
                val bitmap = retriever.getScaledFrameAtTime(
                    (seconds * 1_000_000).toLong(),
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    ANALYSIS_WIDTH,
                    analysisHeight,
                )
                if (bitmap == null) {
                    if (++consecutiveMisses >= MAX_CONSECUTIVE_MISSES) break
                } else {
                    consecutiveMisses = 0
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    analyzeFrame(pixels, bitmap.width, bitmap.height, seconds)?.let { scanned += it }
                    bitmap.recycle()
                }
                index++
            }
            scanned
        }
        if (samples.isEmpty()) {
            warnings += "No decodable video frames were found for thumbnails."
            return emptyList()
        }

        val span = samples.lastOrNull()?.metrics?.seconds ?: 0.0
        val scored = rankSamples(samples, ocrSeconds, span)
        val basis = duration?.toDouble()?.takeIf { it >= 1.0 } ?: span.coerceAtLeast(4.0)
        val minGap = (basis * 0.08).coerceIn(2.5, 20.0)
        val picked = selectDiverse(scored, MAX_THUMBNAILS, minGap)
        if (picked.isEmpty()) {
            warnings += "No suitable dish-photo frame was found."
            return emptyList()
        }

        val candidates = mutableListOf<ThumbCandidate>()
        for (sample in picked) {
            currentCoroutineContext().ensureActive()
            val analysis = retriever.getScaledFrameAtTime(
                (sample.seconds * 1_000_000).toLong(),
                MediaMetadataRetriever.OPTION_CLOSEST,
                ANALYSIS_WIDTH,
                analysisHeight,
            )
            val centroid = analysis?.let { saliencyCentroidOf(it) } ?: (0.5f to 0.5f)
            analysis?.recycle()
            val frame = retriever.getFrameAtTime(
                (sample.seconds * 1_000_000).roundToLong(),
                MediaMetadataRetriever.OPTION_CLOSEST,
            )
            if (frame == null) {
                warnings += "A thumbnail candidate could not be cropped: the video frame could not be read."
                continue
            }
            try {
                val (cx, cy) = centroid
                val (x, y, side) = squareCropWindow(frame.width, frame.height, cx, cy)
                val crop = Bitmap.createBitmap(frame, x, y, side, side)
                val outputSize = minOf(OUTPUT_SIZE, side).coerceAtLeast(1)
                val scaled = if (crop.width == outputSize) {
                    crop
                } else {
                    Bitmap.createScaledBitmap(crop, outputSize, outputSize, true).also {
                        if (it !== crop) crop.recycle()
                    }
                }
                val jpeg = scaled.toJpeg()
                scaled.recycle()
                if (jpeg != null) {
                    candidates += ThumbCandidate(sample.seconds.roundToLong(), sample.score, jpeg)
                } else {
                    warnings += "A cropped thumbnail came back empty."
                }
            } finally {
                frame.recycle()
            }
        }
        return candidates
    }

    private fun saliencyCentroidOf(bitmap: Bitmap): Pair<Float, Float> {
        // Measure the centroid on the tiny analysis copy; the crop is expressed
        // in normalised coordinates, so the full frame uses the same point.
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return saliencyCentroid(pixels, width, height)
    }

    private fun Bitmap.toJpeg(): ByteArray? {
        val output = ByteArrayOutputStream()
        if (!compress(Bitmap.CompressFormat.JPEG, 90, output)) return null
        return output.toByteArray().takeIf { it.size > 2 }
    }

    private companion object {
        const val MAX_THUMBNAILS = 4
        /** Encoded square edge; the server's 600 px is too small for a phone. */
        const val OUTPUT_SIZE = 1280
        const val MAX_CONSECUTIVE_MISSES = 4
    }
}

/**
 * Analyses one already-decoded OCR frame for the dish-photo heuristics at
 * [ANALYSIS_WIDTH], so the import needs only one video decode pass.
 */
internal fun analyzePhotoFrame(bitmap: Bitmap, seconds: Double): AnalyzedFrame? {
    val width = ANALYSIS_WIDTH
    val height = (bitmap.height * width.toDouble() / bitmap.width).roundToInt().coerceAtLeast(1)
    val scaled = if (bitmap.width == width) bitmap else Bitmap.createScaledBitmap(bitmap, width, height, true)
    try {
        val pixels = IntArray(scaled.width * scaled.height)
        scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
        return analyzeFrame(pixels, scaled.width, scaled.height, seconds)
    } finally {
        if (scaled !== bitmap) scaled.recycle()
    }
}
