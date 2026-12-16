package com.reciperepository.app.media.engine.ocr

import com.reciperepository.app.media.evidence.OcrFrameResult
import com.reciperepository.app.media.evidence.OcrLine
import kotlin.math.roundToLong

/** An axis-aligned text box, in the coordinate space of the recognised frame. */
data class OcrBox(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val height: Double get() = bottom - top
}

/** One recognised word-like element, the unit the row merger groups. */
data class OcrElement(val text: String, val box: OcrBox, val score: Double?)

/** Score below which a box is discarded (MEDIA_OCR_SCORE_THRESHOLD). */
// Tuned for PaddleOCR; TextRecognizer lifts ML Kit confidence into this band.
internal const val OCR_SCORE_THRESHOLD = 0.70

/** A lone short word is usually background texture; a confident one is a label. */
// Tuned for PaddleOCR; TextRecognizer lifts ML Kit confidence into this band.
private const val LONE_WORD_MIN_ALNUM = 5
private const val LONE_WORD_MIN_SCORE = 0.95

/** Boxes share a visual row when their vertical extents overlap this much. */
private const val ROW_OVERLAP = 0.5

/**
 * ML Kit's element confidences sit in a lower band than the Paddle/RapidOCR
 * distribution the shared row gates and collapse thresholds were tuned for
 * (real-reel lines cluster ~0.75–0.93 vs ~0.94–1.0 on the server). Lift the
 * score toward the server range so a confident on-device line maps to the same
 * gate outcome.
 */
private const val MLKIT_SCORE_LIFT = 0.35

internal fun calibrateMlKitScore(raw: Double): Double =
    raw + (1.0 - raw) * MLKIT_SCORE_LIFT

/**
 * Applies the frame gate, row merging and lone-word rule of local-media.py's
 * `_paddle_frame_reading` to ML Kit elements. A box is dropped for low
 * confidence or wrong script first; survivors are merged into rows; only then
 * does the lone-word gate judge a row, so a quantity next to its ingredient
 * keeps both.
 *
 * ML Kit reports 0.0 when it has no confidence for an element. Treating that
 * as the server's 0.0 would silently drop every box on devices without
 * confidences, so the caller passes null instead: a null score passes the
 * low-score gate (it is unknown, not low) and the lone-word gate treats it as
 * 0.0, dropping an unconfident short label exactly as Paddle would.
 */
internal fun buildFrameResult(
    elements: List<OcrElement>,
    scoreThreshold: Double = OCR_SCORE_THRESHOLD,
    supportsCjk: Boolean = false,
): OcrFrameResult {
    val kept = elements.mapNotNull { element ->
        val text = element.text.trim().replace(Whitespace, " ")
        if (text.isEmpty()) return@mapNotNull null
        val score = element.score
        if (score != null && score < scoreThreshold) return@mapNotNull null
        if (!textMatchesScript(text, supportsCjk)) return@mapNotNull null
        OcrElement(text, element.box, score)
    }
    val lines = mutableListOf<OcrLine>()
    val allScores = mutableListOf<Double>()
    for (row in mergeRows(kept)) {
        val mean = row.scores.filterNotNull().averageOrNull()
        val words = row.text.split(' ').size
        val alnum = row.text.count { it.isLetterOrDigit() }
        if (words < 2 && alnum < LONE_WORD_MIN_ALNUM && (mean ?: 0.0) < LONE_WORD_MIN_SCORE) continue
        lines += OcrLine(row.text, mean?.roundScore())
        allScores += row.scores.filterNotNull()
    }
    return OcrFrameResult(
        text = lines.joinToString("\n") { it.text },
        score = allScores.averageOrNull()?.roundScore() ?: 0.0,
        lines = lines,
    )
}

/** A frame ML Kit found nothing in, shaped like the server's skipped frame. */
internal fun skippedFrameResult(): OcrFrameResult =
    OcrFrameResult(text = "", score = 0.0, lines = emptyList(), skipped = true)

internal class MergedRow(val text: String, val scores: List<Double?>)

/**
 * Groups boxes into visual rows, top to bottom, each left to right. A box
 * joins the first row holding a box it overlaps vertically by at least half
 * the smaller height. Returns row text and the row's element scores.
 */
internal fun mergeRows(elements: List<OcrElement>): List<MergedRow> {
    val rows = mutableListOf<MutableList<OcrElement>>()
    for (element in elements.sortedWith(compareBy({ it.box.top }, { it.box.left }))) {
        var placed = false
        for (row in rows) {
            if (row.any { overlapsVertically(element.box, it.box) }) {
                row += element
                placed = true
                break
            }
        }
        if (!placed) rows += mutableListOf(element)
    }
    return rows
        .sortedBy { row -> row.sumOf { (it.box.top + it.box.bottom) / 2.0 } / row.size }
        .map { row ->
            val ordered = row.sortedBy { it.box.left }
            MergedRow(ordered.joinToString(" ") { it.text }, ordered.map { it.score })
        }
}

private fun overlapsVertically(first: OcrBox, second: OcrBox): Boolean {
    val overlap = minOf(first.bottom, second.bottom) - maxOf(first.top, second.top)
    val smaller = minOf(first.height, second.height)
    return smaller > 0 && overlap >= smaller * ROW_OVERLAP
}

/**
 * PP-OCR can interpret food texture as repeated CJK glyphs even with a Latin
 * recogniser. Confidence alone cannot remove that, because the recogniser is
 * certain; a CJK-majority line is rejected unless the model reads CJK scripts.
 */
private fun textMatchesScript(text: String, supportsCjk: Boolean): Boolean {
    val letters = text.count { it.isLetter() }
    if (letters == 0) return true
    val cjk = text.count { isCjk(it) }
    return supportsCjk || cjk * 2 <= letters
}

private fun isCjk(character: Char): Boolean = character in '\u3040'..'\u30ff' ||
    character in '\u1100'..'\u11ff' ||
    character in '\uac00'..'\ud7af' ||
    character in '\u3400'..'\u4dbf' ||
    character in '\u4e00'..'\u9fff' ||
    character in '\uf900'..'\ufaff'

private fun List<Double>.averageOrNull(): Double? = if (isEmpty()) null else sum() / size

private fun Double.roundScore(): Double = (this * 10_000).roundToLong() / 10_000.0

private val Whitespace = Regex("\\s+")
