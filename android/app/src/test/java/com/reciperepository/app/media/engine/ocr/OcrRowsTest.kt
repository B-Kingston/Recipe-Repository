package com.reciperepository.app.media.engine.ocr

import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.double
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrRowsTest {

    @Test
    fun mergesRowsAndAppliesTheFrameGates() {
        val elements = listOf(
            element("2", 0.0, 0.0, 20.0, 20.0, 0.99),
            element("tbsp", 25.0, 1.0, 70.0, 19.0, 0.90),
            element("oil", 75.0, 0.0, 110.0, 20.0, 0.80),
            element("Salt", 0.0, 40.0, 50.0, 60.0, 0.98),
            // A confident lone label survives; junk does not.
            element("SALT", 0.0, 80.0, 60.0, 100.0, 0.99),
            element("SLS", 0.0, 110.0, 30.0, 130.0, 0.879),
            element("fish", 0.0, 150.0, 50.0, 170.0, 0.40),
        )
        val result = buildFrameResult(elements)
        assertEquals("2 tbsp oil\nSalt\nSALT", result.text)
        assertEquals(listOf("2 tbsp oil", "Salt", "SALT"), result.lines.map { it.text })
        assertEquals(0.8967, result.lines[0].score!!, 0.0001)
        assertEquals(0.98, result.lines[1].score!!, 0.0001)
        assertEquals(false, result.skipped)
    }

    @Test
    fun calibratesMlKitsLowerConfidenceBandForTheSharedGates() {
        assertEquals(0.8895, calibrateMlKitScore(0.83), 1e-9)
        assertEquals(0.8375, calibrateMlKitScore(0.75), 1e-9)
        assertEquals(1.0, calibrateMlKitScore(1.0), 1e-9)
    }

    @Test
    fun rejectsCjkFromTheLatinRecogniser() {
        val result = buildFrameResult(
            listOf(element("鱼香肉丝", 0.0, 0.0, 100.0, 20.0, 0.99)),
        )
        assertEquals("", result.text)
        assertTrue(result.lines.isEmpty())
    }

    @Test
    fun rowMergingKeepsEveryInputWord() {
        val words = listOf("a", "b", "c", "d", "e", "f", "g", "h")
        runBlocking {
            checkAll(
                Arb.list(Arb.int(0..7), 0..40),
                Arb.list(Arb.double(0.0..200.0), 0..4),
            ) { indexes, tops ->
                val elements = indexes.map { index ->
                    val top = tops.getOrElse(index) { 0.0 }
                    element(words[index], index * 3.0, top, index * 3.0 + 2.0, top + 10.0, 0.99)
                }
                val rows = mergeRows(elements)
                assertEquals(elements.size, rows.sumOf { it.text.split(' ').size })
                buildFrameResult(elements)
            }
        }
    }

    @Test
    fun arbitraryBoxesNeverThrow() {
        runBlocking {
            checkAll(
                Arb.list(Arb.string(1..10), 0..20),
                Arb.list(Arb.double(0.0..500.0), 0..8),
                Arb.list(Arb.boolean(), 0..20),
            ) { texts, coordinates, scoreFlags ->
                val elements = texts.mapIndexed { index, text ->
                    val left = coordinates.getOrElse(index) { 0.0 }
                    val top = coordinates.getOrElse(index + 1) { left }
                    OcrElement(
                        text = text,
                        box = OcrBox(left, top, left + 10, top + 10),
                        score = if (scoreFlags.getOrElse(index) { true }) 0.9 else null,
                    )
                }
                val result = buildFrameResult(elements)
                assertTrue(result.lines.size <= elements.size)
                assertTrue(result.score in 0.0..1.0)
            }
        }
    }

    private fun element(
        text: String,
        left: Double,
        top: Double,
        right: Double,
        bottom: Double,
        score: Double,
    ) = OcrElement(text, OcrBox(left, top, right, bottom), score)
}
