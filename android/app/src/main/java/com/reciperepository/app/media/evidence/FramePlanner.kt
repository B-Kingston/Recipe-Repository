package com.reciperepository.app.media.evidence

import kotlin.math.floor
import kotlin.math.min

/** Upper bound on OCR frame jobs per extraction (media.rs `OCR_MAX_FRAME_JOBS`). */
const val OCR_MAX_FRAME_JOBS: Int = 160

/** OCR cadence of the steady grid. */
private const val OCR_BASE_HZ: Double = 1.0

/**
 * A sample is a shot-change onset when its luma-change score is a local peak and
 * at least this multiple of the median score around it. Handheld footage never
 * goes quiet, so the ratio follows each video's own level of motion instead of a
 * fixed YDIF threshold.
 */
private const val OCR_CUT_RATIO: Double = 2.0

/** Half-width of the median window, in seconds of video. */
private const val OCR_CUT_WINDOW_SECONDS: Double = 1.0

/** A peak below this YDIF is sensor noise on static footage. */
private const val OCR_CUT_MIN_YDIF: Double = 1.0

/** Per-sample change evidence emitted by ffmpeg's signalstats pass. */
data class FrameSignal(val seconds: Double, val ydif: Double)

/**
 * The extracted OCR candidate frames plus their change timeline.
 * [frames] are the frame file names in extraction order; their count is the
 * candidate count the planner reasons about.
 */
data class FrameSample(
    val frames: List<String>,
    val interval: Int,
    val signals: List<FrameSignal>,
)

/**
 * One frame selected for OCR. [priority] is 0 for a shot-change onset or the
 * first sample (thinned only when those alone exceed the budget) and 1 for a
 * steady-grid sample (thinned first).
 */
data class OcrJob(val frame: String, val seconds: Double, val priority: Int)

/** A planned OCR pass plus anything the planner had to fall back on. */
data class OcrPlan(val jobs: List<OcrJob>, val warnings: List<String>)

/**
 * Parses ffmpeg metadata=mode=print output: alternating
 * `frame:N pts:P pts_time:T` and `lavfi.signalstats.YDIF=V` lines. Unpaired or
 * malformed entries are skipped.
 */
fun parseFrameSignals(bytes: ByteArray): List<FrameSignal> {
    val text = String(bytes, Charsets.UTF_8)
    val signals = mutableListOf<FrameSignal>()
    var pendingSeconds: Double? = null
    for (rawLine in text.lineSequence()) {
        val line = rawLine.trimWhitespace()
        if (line.startsWith("frame:")) {
            val position = line.indexOf("pts_time:")
            if (position >= 0) {
                pendingSeconds = line.substring(position + "pts_time:".length).trimWhitespace().toDoubleOrNull()
            }
        } else if (line.startsWith("lavfi.signalstats.YDIF=")) {
            val value = line.removePrefix("lavfi.signalstats.YDIF=").trimWhitespace().toDoubleOrNull()
            val seconds = pendingSeconds
            pendingSeconds = null
            if (seconds != null && value != null) signals += FrameSignal(seconds, value)
        }
    }
    return signals
}

/**
 * Flags the samples that look like a shot change: a local peak of the luma-change
 * score that stands at least [ratio] times above the median of the [halfWindow]
 * samples on either side (and above [OCR_CUT_MIN_YDIF]). A cut spikes for one
 * sample and falls back, so the peak rule keeps one onset per cut. The first
 * sample never counts: its score is always zero.
 */
fun cutOnsets(ydif: List<Double>, ratio: Double, halfWindow: Int): List<Boolean> {
    val onsets = MutableList(ydif.size) { false }
    val window = ArrayList<Double>()
    val span = halfWindow.coerceAtLeast(0)
    for (index in 1 until ydif.size) {
        val value = ydif[index]
        if (value < OCR_CUT_MIN_YDIF ||
            value < ydif[index - 1] ||
            (index + 1 < ydif.size && value <= ydif[index + 1])
        ) {
            continue
        }
        window.clear()
        val from = (index - span).coerceAtLeast(0)
        val to = if (span >= ydif.size - index) ydif.size else index + span + 1
        for (sample in from until to) window += ydif[sample]
        window.sort()
        val middle = window.size / 2
        val median = if (window.size % 2 == 1) {
            window[middle]
        } else {
            (window[middle - 1] + window[middle]) / 2.0
        }
        onsets[index] = value >= ratio * median
    }
    return onsets
}

/**
 * Plans which extracted frames are worth an OCR pass: a steady grid at 1 Hz plus
 * every shot-change onset. Onsets are extra samples on top of the grid, not
 * replacements. The global job budget is enforced last by thinning the grid
 * evenly over time; onsets go only when they alone exceed it.
 */
fun planOcrJobs(sample: FrameSample, frameRate: Double): OcrPlan {
    val frames = sample.frames
    if (frames.isEmpty()) return OcrPlan(emptyList(), emptyList())
    val sampleHz = rateAtLeastOne(frameRate) / sample.interval.coerceAtLeast(1).toDouble()
    val stride = roundedCount(sampleHz / min(OCR_BASE_HZ, sampleHz)).coerceAtLeast(1)
    if (sample.signals.isEmpty()) {
        return OcrPlan(uniformJobs(frames, sample.interval, frameRate, stride), emptyList())
    }
    val warnings = mutableListOf<String>()
    if (sample.signals.size < frames.size) {
        warnings += "The OCR change timeline ended before the frames did; later frames use the uniform fallback."
    }
    val count = minOf(frames.size, sample.signals.size)
    val ydif = sample.signals.take(count).map { if (it.ydif.isFinite()) it.ydif else 0.0 }
    val halfWindow = roundedCount(sampleHz * OCR_CUT_WINDOW_SECONDS).coerceAtLeast(1)
    val onsets = cutOnsets(ydif, OCR_CUT_RATIO, halfWindow)
    val jobs = mutableListOf<OcrJob>()
    for (index in 0 until count) {
        val priority = when {
            index == 0 || onsets[index] -> 0
            index % stride == 0 -> 1
            else -> continue
        }
        jobs += OcrJob(frames[index], sample.signals[index].seconds, priority)
    }
    // Metadata output can be truncated independently of JPEG extraction; keep
    // the unmatched tail on the steady grid rather than lose its coverage.
    for (index in count until frames.size) {
        if (index % stride == 0) {
            jobs += OcrJob(frames[index], index * sample.interval.toDouble() / rateAtLeastOne(frameRate), 1)
        }
    }
    return OcrPlan(enforceJobCap(jobs), warnings)
}

/**
 * Trims an oversized plan down to [OCR_MAX_FRAME_JOBS] by dropping steady-grid
 * samples evenly across time, keeping the onsets unless they alone exceed the
 * budget.
 */
fun enforceJobCap(jobs: List<OcrJob>): List<OcrJob> {
    if (jobs.size <= OCR_MAX_FRAME_JOBS) return jobs
    val overflow = jobs.size - OCR_MAX_FRAME_JOBS
    val removable = jobs.indices.filter { jobs[it].priority == 1 }
    var kept = jobs
    val drop = minOf(removable.size, overflow)
    if (drop > 0) {
        val doomed = (0 until drop)
            .map { step -> (((step + 0.5) * removable.size / drop).toInt()).coerceAtMost(removable.size - 1) }
            .map { removable[it] }
            .toSet()
        kept = jobs.filterIndexed { index, _ -> index !in doomed }
    }
    // Pathological fallback (more onsets than the budget): keep exactly the
    // budget, spread evenly over the remaining jobs from the first, in order.
    if (kept.size > OCR_MAX_FRAME_JOBS) {
        val total = kept.size
        val chosen = (0 until OCR_MAX_FRAME_JOBS).map { step -> step * total / OCR_MAX_FRAME_JOBS }.toSet()
        kept = kept.filterIndexed { index, _ -> index in chosen }
    }
    return kept
}

/**
 * The plain steady grid, used when the change signal is unavailable: every
 * [stride]-th candidate, thinned to at most [OCR_MAX_FRAME_JOBS] evenly over the
 * video.
 */
fun uniformJobs(frames: List<String>, interval: Int, frameRate: Double, stride: Int): List<OcrJob> {
    val step = maxOf(stride, (frames.size + OCR_MAX_FRAME_JOBS - 1) / OCR_MAX_FRAME_JOBS).coerceAtLeast(1)
    return frames.withIndex()
        .filter { (index, _) -> index % step == 0 }
        .map { (index, frame) ->
            OcrJob(frame, index * interval.toDouble() / rateAtLeastOne(frameRate), 1)
        }
}

/** Rust's `f64::max(1.0)`, whose NaN behaviour is "return the other argument". */
private fun rateAtLeastOne(rate: Double): Double = when {
    rate.isNaN() -> 1.0
    rate < 1.0 -> 1.0
    else -> rate
}

/** Rust's `x.round() as usize` for the positive values the planner produces. */
private fun roundedCount(value: Double): Int = when {
    value.isNaN() || value <= 0.0 -> 0
    value >= Int.MAX_VALUE -> Int.MAX_VALUE
    else -> floor(value + 0.5).toInt()
}
