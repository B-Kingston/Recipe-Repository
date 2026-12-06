package com.reciperepository.app.media.evidence

import com.reciperepository.app.domain.charCount
import io.kotest.property.Arb
import io.kotest.property.arbitrary.double
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrPropertyTest {
    @Test
    fun cleaning_arbitrary_unicode_settles_and_never_throws() {
        runBlocking {
            checkAll(300, Arb.list(Arb.string(0..30), 0..6)) { rows ->
                // The server strips edge punctuation once and its numeric-context
                // gate can see a token in a row the readability filter then drops,
                // so a contrived row can change again on a second pass. Cleaning
                // must always settle, and the settled text must be a fixed point.
                val settled = cleanUntilFixed(rows.map { OcrRow(it) })
                if (settled != null) assertEquals(settled.plain(), cleanOcrRows(settled.rows)?.plain())

                val frames = rows.map { OcrFrameResult(text = it, score = 0.0, lines = emptyList()) }
                val snippets = cleanOcrBatch(frames, 0.25)
                assertTrue(snippets.size <= frames.size)
                snippets.forEach { snippet ->
                    assertTrue(snippet.timestampSeconds >= 0)
                    assertTrue(snippet.text.isNotEmpty())
                }
            }

            // Characters the OCR engine really produces: emoji, combining marks,
            // Arabic, bidi controls, fractions, counters, a NUL.
            val awkward = listOf(
                "🧑‍🍳 cuisine", "e\u0301clair", "مرحبا بالعالم", "\u200f", "½ cup sugar",
                "00:00:00.000", "Ⅻ", "🌶️", "DOUBLE  SPACED", "\u0000", "ﬁne",
            )
            val awkwardArb = Arb.int(0 until awkward.size).map { awkward[it] }
            checkAll(200, Arb.list(awkwardArb, 0..8)) { rows ->
                val settled = cleanUntilFixed(rows.map { OcrRow(it, 0.99) })
                if (settled != null) assertEquals(settled.plain(), cleanOcrRows(settled.rows)?.plain())
            }

            // Alphanumeric rows: the server's single pass is idempotent here, so
            // the pipeline relies on one application.
            val words = listOf("salt", "pepper", "miso", "rice", "place", "cook", "لغة", "cuisine")
            checkAll(200, Arb.list(Arb.string(0..12), 0..6)) { tails ->
                val rows = tails.mapIndexed { index, tail ->
                    val junk = tail.filter { it.isLetterOrDigit() || it == ' ' }
                    "${words[index % words.size]} $junk"
                }
                val first = cleanOcrRows(rows.map { OcrRow(it) })
                assertEquals(first?.plain(), first?.let { cleanOcrRows(it.rows)?.plain() })
            }
        }
    }

    /** Applies cleaning until the text stops changing; `null` when the input is rejected. */
    private fun cleanUntilFixed(rows: List<OcrRow>): OcrReading? {
        var reading = cleanOcrRows(rows) ?: return null
        repeat(2 * rows.sumOf { it.text.charCount() } + 4) {
            val next = cleanOcrRows(reading.rows)
                ?: throw AssertionError("cleaning rejected its own output for $rows")
            if (next.plain() == reading.plain()) return reading
            reading = next
        }
        throw AssertionError("cleaning did not settle for $rows")
    }

    @Test
    fun collapse_arbitrary_readings_never_throws_and_keeps_its_contract() {
        runBlocking {
            val rowTexts = listOf(
                "Creamy Miso Protein Pasta", "Add 2 tbsp white miso", "Add 3 cups of rice",
                "STEP 2 BLEND TOFU WITH MISO AND GARLIC", "salt", "", "🥣 cuisine",
                "مرحبا بالعالم", "00:00:00.000", "½ cup sugar", "KENWOOD", "KENWOOD with",
                "Fold the rice with the mix", "Place the rice on the serving plate",
            )
            val rowsArb = Arb.list(Arb.int(0 until rowTexts.size).map { rowTexts[it] }, 0..3)
            checkAll(300, Arb.list(rowsArb, 0..12)) { rowLists ->
                val readings = rowLists.mapIndexed { index, rows ->
                    if (index % 4 == 3) {
                        null
                    } else {
                        OcrReading(rows.map { OcrRow(it, score = if (index % 2 == 0) 0.99 else null) })
                    }
                }
                val jobs = readings.indices.map { OcrJob("frame-$it", it * 0.25, if (it % 5 == 0) 0 else 1) }
                val outcome = collapseOcrReadings(jobs, readings)
                assertEquals(jobs.size, outcome.cardOfSlot.size)
                val kept = outcome.cards.filter { it.kept }
                assertEquals(kept.map { it.text }, outcome.snippets.map { it.text })
                assertEquals(kept.map { it.seconds }, outcome.snippets.map { it.timestampSeconds })
                assertTrue(outcome.snippets.size <= readings.count { it != null })
                outcome.snippets.forEach { assertTrue(it.text.isNotEmpty()) }
            }
        }
    }

    @Test
    fun edit_distance_is_a_metric() {
        runBlocking {
            checkAll(
                300,
                Arb.list(Arb.int(97..122), 0..10),
                Arb.list(Arb.int(97..122), 0..10),
                Arb.list(Arb.int(97..122), 0..10),
            ) { a, b, c ->
                assertEquals(editDistance(a, b), editDistance(b, a))
                assertEquals(0, editDistance(a, a))
                assertTrue(editDistance(a, c) <= editDistance(a, b) + editDistance(b, c))
                assertTrue(keySimilarity(a, b) in 0.0..1.0)
                assertEquals(keySimilarity(a, b), keySimilarity(b, a), 0.0)
            }
        }
    }

    @Test
    fun frame_planner_stays_inside_the_budget_and_the_video() {
        runBlocking {
            checkAll(
                300,
                Arb.int(0..300),
                Arb.int(1..16),
                Arb.double(1.0, 120.0),
                Arb.int(0..300),
                Arb.list(Arb.double(0.0, 50.0), 0..300),
            ) { frameCount, interval, frameRate, signalCount, ydifs ->
                // Kotest includes NaN and infinities among double edge cases; the
                // planner treats a non-finite rate as 1 Hz, so the test does too.
                val rate = if (frameRate.isNaN() || frameRate < 1.0) 1.0 else frameRate
                val frames = (1..frameCount).map { "frame-$it.jpg" }
                val count = minOf(signalCount, frameCount)
                val signals = (0 until count).map { index ->
                    FrameSignal(index * interval / rate, ydifs.getOrElse(index) { 0.0 })
                }
                val plan = planOcrJobs(FrameSample(frames, interval, signals), frameRate)
                assertTrue(plan.jobs.size <= OCR_MAX_FRAME_JOBS)
                assertTrue(plan.jobs.all { it.frame in frames })
                assertTrue(plan.jobs.all { it.priority == 0 || it.priority == 1 })
                assertTrue(plan.jobs.zipWithNext().all { (a, b) -> a.seconds <= b.seconds })
                val duration = frameCount * interval / rate
                assertTrue(plan.jobs.all { it.seconds >= 0.0 && it.seconds <= duration + 1e-9 })
                if (frameCount > 0) assertTrue(plan.jobs.isNotEmpty())
            }

            // The ffmpeg signal parser tolerates arbitrary bytes.
            checkAll(200, Arb.string(0..200)) { text -> parseFrameSignals(text.toByteArray(Charsets.UTF_8)) }
        }
    }
}
