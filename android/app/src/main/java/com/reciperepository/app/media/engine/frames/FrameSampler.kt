package com.reciperepository.app.media.engine.frames

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.reciperepository.app.media.evidence.OCR_FRAME_WIDTH
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Decodes single frames from a video on demand through one
 * [MediaMetadataRetriever]. The OCR lane reads only its planned 1 Hz frames;
 * no separate candidate scan pass or retained frame files are needed.
 */
class FrameSampler(video: File) : Closeable {

    private val retriever = MediaMetadataRetriever().apply {
        setDataSource(video.absolutePath)
    }
    private val displayWidth: Int
    private val displayHeight: Int

    /** Clip duration in seconds, or null when the container does not report it. */
    val durationSeconds: Double?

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

    private fun MediaMetadataRetriever.intMetadata(key: Int): Int? =
        extractMetadata(key)?.toIntOrNull()
}
