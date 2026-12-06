package com.reciperepository.app.media.engine.frames

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailHeuristicsTest {

    @Test
    fun texturedColourfulFoodOutranksAFlatField() {
        val busy = analyze(dishFrame(128, 72, 0.5f, 0.5f), 128, 72, 1.0)
        val flat = analyze(solid(128, 72, 0xff767068.toInt()), 128, 72, 1.5)
        val ranked = rankSamples(listOf(busy, flat), emptyList(), 2.0)
        assertEquals(2, ranked.size)
        assertEquals(0, ranked[0].index)
        assertTrue(ranked[0].score > ranked[1].score)
    }

    @Test
    fun captionsDemoteAndWashedOutFramesNeverRank() {
        val early = analyze(dishFrame(128, 72, 0.5f, 0.5f), 128, 72, 2.0)
        val late = analyze(dishFrame(128, 72, 0.5f, 0.5f), 128, 72, 25.0)
        val ranked = rankSamples(listOf(early, late), listOf(2), 30.0)
        assertEquals(1, ranked[0].index)

        val dark = analyze(solid(128, 72, 0xff080808.toInt()), 128, 72, 5.0)
        assertTrue(rankSamples(listOf(dark), emptyList(), 5.0).isEmpty())
        assertEquals(0.15f, exposureFactor(10f), 0f)
        assertEquals(1f, exposureFactor(100f), 0f)
        assertEquals(0.15f, exposureFactor(240f), 0f)
    }

    @Test
    fun centroidFollowsTheDishAndFlatsStayCentred() {
        val left = saliencyCentroid(dishFrame(128, 72, 0.22f, 0.5f), 128, 72)
        val middle = saliencyCentroid(dishFrame(128, 72, 0.5f, 0.5f), 128, 72)
        assertTrue(left.first < middle.first - 0.04f)
        assertTrue(left.first > 0.18f && left.first < 0.45f)
        val blank = saliencyCentroid(solid(128, 72, 0xff787878.toInt()), 128, 72)
        assertTrue(abs(blank.first - 0.5f) < 0.01f && abs(blank.second - 0.5f) < 0.01f)
    }

    @Test
    fun cropWindowsAreSquareAndClampedInsideTheFrame() {
        assertEquals(CropWindow(840, 0, 1080), squareCropWindow(1920, 1080, 0.95f, 0.05f))
        assertEquals(CropWindow(0, 560, 720), squareCropWindow(720, 1280, 0.5f, 0.99f))
        assertEquals(CropWindow(0, 0, 600), squareCropWindow(600, 600, 0f, 0f))
    }

    @Test
    fun selectionEnforcesSceneGapThenRelaxesAndDropsDuplicates() {
        val spaced = listOf(
            scored(0.0, 1.0f, 10),
            scored(5.0, 0.9f, 70),
            scored(10.0, 0.8f, 140),
            scored(15.0, 0.7f, 210),
        )
        assertEquals(listOf(0.0, 5.0, 10.0), selectDiverse(spaced, 3, 8.0).map { it.seconds }.sorted())

        val duplicates = listOf(scored(0.0, 1.0f, 42), scored(9.0, 0.95f, 42))
        assertEquals(1, selectDiverse(duplicates, 2, 5.0).size)
    }

    @Test
    fun heuristicsNeverThrowAndStayFinite() {
        runBlocking {
            checkAll(Arb.int(3..40), Arb.int(3..40), Arb.long()) { width, height, seed ->
                var state = seed
                val pixels = IntArray(width * height) {
                    state = state * 6364136223846793005L + 1442695040888963407L
                    state.toInt()
                }
                val analyzed = analyzeFrame(pixels, width, height, 1.5)
                    ?: error("frame should analyse")
                val metrics = analyzed.metrics
                assertTrue(metrics.lumaMean.isFinite() && metrics.lumaMean in 0f..255f)
                assertTrue(metrics.colorfulness.isFinite() && metrics.colorfulness >= 0f)
                assertTrue(metrics.saturation.isFinite() && metrics.saturation >= 0f)
                assertTrue(metrics.texture.isFinite() && metrics.texture >= 0f)
                assertTrue(metrics.sharpness.isFinite() && metrics.sharpness >= 0f)
                assertTrue(analyzed.signature.distanceTo(analyzed.signature) == 0f)
                val (cx, cy) = saliencyCentroid(pixels, width, height)
                assertTrue(cx in 0f..1f && cy in 0f..1f)
                val crop = squareCropWindow(width, height, cx, cy)
                assertTrue(crop.x >= 0 && crop.y >= 0)
                assertTrue(crop.x + crop.side <= width && crop.y + crop.side <= height)
            }
        }
    }

    private fun analyze(pixels: IntArray, width: Int, height: Int, seconds: Double): AnalyzedFrame =
        analyzeFrame(pixels, width, height, seconds) ?: error("frame should analyse")

    private fun solid(width: Int, height: Int, colour: Int): IntArray = IntArray(width * height) { colour }

    /** A saturated, textured warm disc on a neutral kitchen backdrop. */
    private fun dishFrame(width: Int, height: Int, cx: Float, cy: Float): IntArray {
        val pixels = IntArray(width * height) { 0xff767068.toInt() }
        val radius = (minOf(width, height) * 0.32f).coerceAtLeast(4f)
        val centreX = cx * width
        val centreY = cy * height
        for (v in 0 until height) {
            for (u in 0 until width) {
                val dx = u - centreX
                val dy = v - centreY
                if (dx * dx + dy * dy <= radius * radius) {
                    val grain = ((u * 7 + v * 13) % 37)
                    val red = (205 - grain / 2).coerceAtLeast(0)
                    val green = 96 + grain / 3
                    pixels[v * width + u] = (0xFF shl 24) or (red shl 16) or (green shl 8) or 52
                }
            }
        }
        return pixels
    }

    private fun scored(seconds: Double, score: Float, fill: Int): ScoredSample = ScoredSample(
        index = (seconds * 10).toInt(),
        seconds = seconds,
        score = score,
        signature = Signature(ByteArray(Signature.SIGNATURE_CELLS) { fill.toByte() }),
    )
}
