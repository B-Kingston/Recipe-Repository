package com.reciperepository.app.media.engine.frames

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Pure heuristic scoring ported from src/thumbs.rs. Samples are tiny ARGB
 * frames; nothing here touches Android.
 */

class FrameMetrics(
    val seconds: Double,
    val lumaMean: Float,
    val colorfulness: Float,
    val saturation: Float,
    val warmth: Float,
    val texture: Float,
    val sharpness: Float,
)

class Signature(private val cells: ByteArray) {
    val value: ByteArray get() = cells

    fun distanceTo(other: Signature): Float {
        var total = 0
        for (index in cells.indices) {
            total += abs((cells[index].toInt() and 0xFF) - (other.cells[index].toInt() and 0xFF))
        }
        return total.toFloat() / SIGNATURE_CELLS
    }

    companion object {
        const val SIDE = 16
        const val SIGNATURE_CELLS = SIDE * SIDE
    }
}

data class AnalyzedFrame(val metrics: FrameMetrics, val signature: Signature)

internal class ScoredSample(
    val index: Int,
    val seconds: Double,
    val score: Float,
    val signature: Signature,
)

/** One square crop in full-resolution pixels. */
internal data class CropWindow(val x: Int, val y: Int, val side: Int)

internal const val ANALYSIS_WIDTH = 128

/** Fallback photo sampling when the OCR lane supplied no frames; matches its 1 Hz grid. */
internal const val SCAN_HZ = 1.0
internal const val HEAD_SKIP_SECONDS = 0.75
internal const val TAIL_SKIP_FRACTION = 0.04f
internal const val TEXT_PENALTY_SECONDS = 2.0
internal const val DUPLICATE_MEAN_DISTANCE = 9.0f

private const val TEXT_PENALTY_MULTIPLIER = 0.7f
private const val WEIGHT_COLORFULNESS = 0.30f
private const val WEIGHT_SATURATION = 0.15f
private const val WEIGHT_WARMTH = 0.10f
private const val WEIGHT_TEXTURE = 0.25f
private const val WEIGHT_SHARPNESS = 0.20f

/** Rust's f32::EPSILON, used for "the range is flat" comparisons. */
private const val FLOAT_EPSILON = 1.1920929e-7f

private fun Float.squareRoot(): Float = kotlin.math.sqrt(toDouble()).toFloat()

/**
 * Measures one ARGB frame: colour, centre-weighted saturation, warmth, Sobel
 * edge density and Laplacian sharpness, plus a tiny grayscale signature.
 * Returns null only for degenerate sizes.
 */
internal fun analyzeFrame(
    argb: IntArray,
    width: Int,
    height: Int,
    seconds: Double,
): AnalyzedFrame? {
    if (argb.size < width * height || width < 3 || height < 3) return null
    val pixels = width * height
    val gray = IntArray(pixels)
    var lumaSum = 0f
    // Centre weighting: a Gaussian bump keeps the composition preference
    // without hard-cropping the statistics.
    val sigmaSquared = 2f * 0.28f * 0.28f
    val rowWeight = FloatArray(height) { v ->
        val dv = (v + 0.5f) / height - 0.5f
        exp((-dv * dv / sigmaSquared).toDouble()).toFloat()
    }
    val columnWeight = FloatArray(width) { u ->
        val du = (u + 0.5f) / width - 0.5f
        exp((-du * du / sigmaSquared).toDouble()).toFloat()
    }
    var weightedSaturation = 0f
    var weightTotal = 0f
    var warmCount = 0
    var rgMean = 0f
    var ybMean = 0f
    var rgSquared = 0f
    var ybSquared = 0f
    for (v in 0 until height) {
        for (u in 0 until width) {
            val pixel = argb[v * width + u]
            val r = ((pixel shr 16) and 0xFF).toFloat()
            val g = ((pixel shr 8) and 0xFF).toFloat()
            val b = (pixel and 0xFF).toFloat()
            val luma = 0.299f * r + 0.587f * g + 0.114f * b
            gray[v * width + u] = luma.roundToInt()
            lumaSum += luma
            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            val weight = rowWeight[v] * columnWeight[u]
            weightedSaturation += weight * (max - min) / 255f
            weightTotal += weight
            if (r >= b + 14f && r >= g && luma > 40f) warmCount++
            val rg = r - g
            val yb = 0.5f * (r + g) - b
            rgMean += rg
            ybMean += yb
            rgSquared += rg * rg
            ybSquared += yb * yb
        }
    }
    val pixelCount = pixels.toFloat()
    val lumaMean = lumaSum / pixelCount
    val saturation = weightedSaturation / maxOf(weightTotal, FLOAT_EPSILON)
    val warmth = warmCount / pixelCount
    // Hasler-Süsstrunk colorfulness: opponent-channel standard deviations
    // plus a third of their mean magnitude.
    val rgAverage = rgMean / pixelCount
    val ybAverage = ybMean / pixelCount
    val colorfulness = (
        (rgSquared / pixelCount - rgAverage * rgAverage).coerceAtLeast(0f).squareRoot() +
            (ybSquared / pixelCount - ybAverage * ybAverage).coerceAtLeast(0f).squareRoot()
        ) + 0.3f * (rgAverage * rgAverage + ybAverage * ybAverage).coerceAtLeast(0f).squareRoot()

    var weightedEdges = 0f
    var laplacianSum = 0f
    var laplacianSquared = 0f
    var laplacianCount = 0
    for (v in 1 until height - 1) {
        for (u in 1 until width - 1) {
            fun at(dv: Int, du: Int) = gray[(v + dv - 1) * width + (u + du - 1)].toFloat()
            val gx = at(2, 0) + 2f * at(2, 1) + at(2, 2) - (at(0, 0) + 2f * at(0, 1) + at(0, 2))
            val gy = at(0, 0) + 2f * at(1, 0) + at(2, 0) - (at(0, 2) + 2f * at(1, 2) + at(2, 2))
            val magnitude = abs(gx) + abs(gy)
            val laplacian = 4f * at(1, 1) - at(0, 1) - at(2, 1) - at(1, 0) - at(1, 2)
            laplacianSum += laplacian
            laplacianSquared += laplacian * laplacian
            laplacianCount++
            if (magnitude > 48f) weightedEdges += rowWeight[v] * columnWeight[u]
        }
    }
    val interior = maxOf(laplacianCount, 1).toFloat()
    val laplacianMean = laplacianSum / interior
    val sharpness = (laplacianSquared / interior - laplacianMean * laplacianMean).coerceAtLeast(0f)
    val texture = weightedEdges / maxOf(weightTotal, FLOAT_EPSILON)
    return AnalyzedFrame(
        FrameMetrics(
            seconds = seconds,
            lumaMean = lumaMean,
            colorfulness = colorfulness,
            saturation = saturation,
            warmth = warmth,
            texture = texture,
            sharpness = sharpness,
        ),
        blockSignature(gray, width, height),
    )
}

private fun blockSignature(gray: IntArray, width: Int, height: Int): Signature {
    val cells = ByteArray(Signature.SIGNATURE_CELLS)
    for (cell in cells.indices) {
        val u = (cell % Signature.SIDE) * width / Signature.SIDE
        val v = (cell / Signature.SIDE) * height / Signature.SIDE
        cells[cell] = gray[v * width + u].toByte()
    }
    return Signature(cells)
}

/**
 * Normalises metrics across the video, composites them and orders survivors
 * best-first. Samples inside the head/tail skip zones or with degenerate
 * exposure never enter the ranking; OCR-caption neighbourhoods are demoted,
 * not removed. Ties keep the earlier sample.
 */
internal fun rankSamples(
    samples: List<AnalyzedFrame>,
    ocrSeconds: List<Long>,
    spanSeconds: Double,
): List<ScoredSample> {
    val tailSkip = spanSeconds * TAIL_SKIP_FRACTION.toDouble()
    val eligible = samples.indices.filter { index ->
        val metrics = samples[index].metrics
        metrics.lumaMean >= 24f &&
            metrics.lumaMean <= 232f &&
            metrics.seconds >= HEAD_SKIP_SECONDS &&
            (spanSeconds <= 0.0 || metrics.seconds <= spanSeconds - tailSkip)
    }
    if (eligible.isEmpty()) return emptyList()

    fun range(pick: (FrameMetrics) -> Float): Pair<Float, Float> {
        var low = Float.POSITIVE_INFINITY
        var high = Float.NEGATIVE_INFINITY
        for (index in eligible) {
            val value = pick(samples[index].metrics)
            low = minOf(low, value)
            high = maxOf(high, value)
        }
        return low to high
    }

    val colorfulness = range { it.colorfulness }
    val saturation = range { it.saturation }
    val warmth = range { it.warmth }
    val texture = range { it.texture }
    val sharpness = range { it.sharpness }
    fun normalise(range: Pair<Float, Float>, value: Float): Float {
        val (low, high) = range
        return if (abs(high - low) < FLOAT_EPSILON) 0.5f else ((value - low) / (high - low)).coerceIn(0f, 1f)
    }

    return eligible.map { index ->
        val (metrics, signature) = samples[index]
        val composite = WEIGHT_COLORFULNESS * normalise(colorfulness, metrics.colorfulness) +
            WEIGHT_SATURATION * normalise(saturation, metrics.saturation) +
            WEIGHT_WARMTH * normalise(warmth, metrics.warmth) +
            WEIGHT_TEXTURE * normalise(texture, metrics.texture) +
            WEIGHT_SHARPNESS * normalise(sharpness, metrics.sharpness)
        val nearText = ocrSeconds.any { abs(metrics.seconds - it) <= TEXT_PENALTY_SECONDS }
        val penalty = if (nearText) TEXT_PENALTY_MULTIPLIER else 1f
        ScoredSample(index, metrics.seconds, composite * exposureFactor(metrics.lumaMean) * penalty, signature)
    }.sortedWith(compareByDescending<ScoredSample> { it.score }.thenBy { it.seconds })
}

/**
 * Full credit through the well-exposed middle, tapering toward washed-out and
 * crushed ends. The gate multiplies the composite rather than removing the
 * sample outright, keeping dim-but-real dish shots eligible.
 */
internal fun exposureFactor(lumaMean: Float): Float = when {
    lumaMean < 70f -> ((lumaMean - 24f) / (70f - 24f)).coerceIn(0.15f, 1f)
    lumaMean > 190f -> ((232f - lumaMean) / (232f - 190f)).coerceIn(0.15f, 1f)
    else -> 1f
}

/**
 * Greedy best-first pick enforcing a minimum temporal gap and a perceptual
 * duplicate check. A relaxed-gap second sweep tops up short videos where
 * strict spacing cannot fill the quota.
 */
internal fun selectDiverse(scored: List<ScoredSample>, max: Int, minGap: Double): List<ScoredSample> {
    val picked = mutableListOf<ScoredSample>()
    for (relaxed in listOf(false, true)) {
        val gap = if (relaxed) minGap / 3.0 else minGap
        for (sample in scored) {
            if (picked.size >= max) break
            if (picked.any { it.index == sample.index }) continue
            val spaced = picked.all { abs(it.seconds - sample.seconds) >= gap }
            val fresh = picked.all { it.signature.distanceTo(sample.signature) >= DUPLICATE_MEAN_DISTANCE }
            if (spaced && fresh) picked += sample
        }
        if (picked.size >= max) break
    }
    return picked
}

/** Squared crop centred near a normalised point, clamped inside the frame. */
internal fun squareCropWindow(width: Int, height: Int, cx: Float, cy: Float): CropWindow {
    val side = minOf(width, height)
    val x = (cx * width - side / 2f).roundToInt().coerceIn(0, width - side)
    val y = (cy * height - side / 2f).roundToInt().coerceIn(0, height - side)
    return CropWindow(x, y, side)
}

/**
 * Centre of mass of the food-evidence signal (centre-weighted saturation
 * times edges), blended toward the geometric centre so a stray glint cannot
 * shove the crop to a corner. Flat input stays centred.
 */
internal fun saliencyCentroid(argb: IntArray, width: Int, height: Int): Pair<Float, Float> {
    if (argb.size < width * height || width < 3 || height < 3) return 0.5f to 0.5f
    fun lumaAt(u: Int, v: Int): Float {
        val pixel = argb[v * width + u]
        return 0.299f * ((pixel shr 16) and 0xFF) +
            0.587f * ((pixel shr 8) and 0xFF) +
            0.114f * (pixel and 0xFF)
    }
    var weightSum = 0f
    var xSum = 0f
    var ySum = 0f
    for (v in 1 until height - 1) {
        for (u in 1 until width - 1) {
            val pixel = argb[v * width + u]
            val r = ((pixel shr 16) and 0xFF).toFloat()
            val g = ((pixel shr 8) and 0xFF).toFloat()
            val b = (pixel and 0xFF).toFloat()
            val saturation = (maxOf(r, g, b) - minOf(r, g, b)) / 255f
            val gx = lumaAt(u + 1, v) - lumaAt(u - 1, v)
            val gy = lumaAt(u, v + 1) - lumaAt(u, v - 1)
            val edge = (abs(gx) + abs(gy)) / 255f
            val weight = (0.15f + saturation) * (0.25f + edge)
            weightSum += weight
            xSum += weight * (u + 0.5f)
            ySum += weight * (v + 0.5f)
        }
    }
    if (weightSum <= FLOAT_EPSILON) return 0.5f to 0.5f
    val cx = (xSum / weightSum / width).coerceIn(0f, 1f)
    val cy = (ySum / weightSum / height).coerceIn(0f, 1f)
    return (0.75f * cx + 0.125f) to (0.75f * cy + 0.125f)
}
