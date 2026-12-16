package com.reciperepository.app.media.evidence

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Types and limits shared by the media engines (media/engine) and the evidence logic
 * (media/evidence). Ported from src/media.rs; one definition each, change only with the
 * orchestrator. The comments on the tuned constants are the server's reasons.
 */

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
 * Upper bound on OCR frame jobs per extraction, so the stage stays well within the
 * media deadline. Longer clips thin the 1 Hz grid evenly over time.
 */
const val OCR_MAX_FRAME_JOBS: Int = 160

/**
 * Cadence of the OCR frame grid: cards held a second or more are found at 1 Hz.
 * Extracting four times as often for shot-change onsets spent several times the
 * decode work for little recipe-fact gain.
 */
const val OCR_SAMPLE_HZ: Double = 1.0

/**
 * Width of each sampled screenshot before OCR: keeps overlay text legible while
 * cutting decode and recognition pixels to a fraction of the old 768 px frames.
 * On-device sweeps on real reels found 512 px preserved the recipe lines that
 * 384 px dropped, at a small cost over 384 and well below the 768 px baseline.
 */
const val OCR_FRAME_WIDTH: Int = 512

/** No channel (audio, OCR frames, dish photos) looks past this many seconds of a video. */
const val MAX_MEDIA_SECONDS: Long = 300
const val MAX_MEDIA_JOB_SECONDS: Long = 10 * 60
const val MAX_DOWNLOAD_BYTES: Long = 60L * 1024 * 1024

/** Disk budget of one download directory; OCR frames are decoded on demand, never written. */
const val MAX_DOWNLOAD_DIR_BYTES: Long = 160L * 1024 * 1024

/** A media work directory older than this is a leftover from a killed run. */
const val STALE_WORKDIR_AGE_MILLIS: Long = 6L * 60 * 60 * 1000
