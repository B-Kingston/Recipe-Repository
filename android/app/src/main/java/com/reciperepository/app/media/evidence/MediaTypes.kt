package com.reciperepository.app.media.evidence

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Types and limits shared by the media engines (media/engine) and the evidence logic
 * (media/evidence). Ported from src/media.rs; one definition each, change only with the
 * orchestrator. The comments on the tuned constants are the server's reasons.
 */

/** Per-sample luma change: the server's ffmpeg signalstats YDIF, here the mean absolute luma difference. */
data class FrameSignal(val seconds: Double, val ydif: Double)

/** One timed stretch of speech (media.rs `TranscriptSegment`). */
@Serializable
data class TranscriptSegment(
    @SerialName("start_seconds") val startSeconds: Double = 0.0,
    @SerialName("end_seconds") val endSeconds: Double = 0.0,
    val text: String = "",
)

/** One visual row of OCR text with the mean confidence of its boxes, or null when unknown. */
data class OcrLine(val text: String, val score: Double?)

/**
 * One frame's OCR reading, the shape pi/local-media.py returns: [lines] are visual rows,
 * [text] their newline join, [skipped] marks a frame the text gate rejected.
 */
data class OcrFrameResult(
    val text: String,
    val score: Double,
    val lines: List<OcrLine>,
    val skipped: Boolean = false,
)

const val HTML_MAX_BYTES: Int = 4 * 1024 * 1024
const val DESCRIPTION_MAX_CHARS: Int = 20_000
const val TRANSCRIPT_MAX_CHARS: Int = 24_000
const val OCR_MAX_CHARS: Int = 60_000

/**
 * Upper bound on OCR frame jobs per extraction, so the stage stays within the media
 * deadline. An oversized plan loses steady-grid samples first, evenly over the video;
 * shot-change onsets are thinned only when they alone exceed the budget.
 */
const val OCR_MAX_FRAME_JOBS: Int = 160

/**
 * Cadence at which frames are sampled as cheap OCR candidates. Higher than the inference
 * cadence: a short card must exist in the candidate timeline before the planner can pick it.
 */
const val OCR_SCAN_HZ: Double = 4.0

/** OCR cadence of the steady grid: cards held a second or more are found at 1 Hz. */
const val OCR_BASE_HZ: Double = 1.0

/**
 * A sample is a shot-change onset when its luma change is a local peak and at least this
 * multiple of the median around it. Handheld footage never goes quiet, so an absolute
 * threshold marks nearly every sample; the ratio follows each video's own motion.
 */
const val OCR_CUT_RATIO: Double = 2.0

/** Half-width of the median window, in seconds of video. */
const val OCR_CUT_WINDOW_SECONDS: Double = 1.0

/** A peak below this is sensor noise on static footage, whatever the median says. */
const val OCR_CUT_MIN_YDIF: Double = 1.0

/** Width of each sampled screenshot before OCR: keeps small overlay text readable. */
const val OCR_FRAME_WIDTH: Int = 768

/** No channel (audio, OCR frames, dish photos) looks past this many seconds of a video. */
const val MAX_MEDIA_SECONDS: Long = 300
const val MAX_MEDIA_JOB_SECONDS: Long = 10 * 60
const val MAX_DOWNLOAD_BYTES: Long = 60L * 1024 * 1024

/** Disk budgets of one job: the download directory, then the sampled frames. */
const val MAX_DOWNLOAD_DIR_BYTES: Long = 160L * 1024 * 1024
const val MAX_FRAMES_BYTES: Long = 128L * 1024 * 1024

/** A media work directory older than this is a leftover from a killed run. */
const val STALE_WORKDIR_AGE_MILLIS: Long = 6L * 60 * 60 * 1000
