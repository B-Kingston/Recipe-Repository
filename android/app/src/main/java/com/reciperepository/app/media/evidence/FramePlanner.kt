package com.reciperepository.app.media.evidence

import kotlin.math.ceil
import kotlin.math.min

/**
 * One frame selected for OCR, [seconds] into the video.
 */
data class OcrJob(val seconds: Double)

/**
 * Plans the OCR pass over a video's 1 Hz grid. A clip up to
 * [OCR_MAX_FRAME_JOBS] seconds keeps every second; a longer clip keeps every
 * stride-th second so the budget is spread evenly over the timeline, matching
 * the server's `plan_ocr_jobs`/`ocr_extract_stride`.
 */
fun planOcrJobs(durationSeconds: Double?): List<OcrJob> {
    if (durationSeconds == null || !durationSeconds.isFinite() || durationSeconds <= 0.0) {
        // Duration metadata is missing; cover the one-second job budget rather than dropping OCR.
        return (0 until OCR_MAX_FRAME_JOBS).map { OcrJob(it / OCR_SAMPLE_HZ) }
    }
    val capped = min(durationSeconds, MAX_MEDIA_SECONDS.toDouble())
    val candidates = ceil(capped * OCR_SAMPLE_HZ).toInt().coerceAtLeast(1)
    val stride = ((candidates + OCR_MAX_FRAME_JOBS - 1) / OCR_MAX_FRAME_JOBS).coerceAtLeast(1)
    return (0 until candidates step stride).map { OcrJob(it / OCR_SAMPLE_HZ) }
}
