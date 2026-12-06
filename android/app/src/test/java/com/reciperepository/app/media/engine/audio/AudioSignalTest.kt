package com.reciperepository.app.media.engine.audio

import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.float
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSignalTest {

    @Test
    fun downmixAveragesFramesAndIgnoresAPartialTail() {
        assertArrayEquals(floatArrayOf(2f, 3f), downmixToMono(floatArrayOf(1f, 3f, 2f, 4f), 2), 0f)
        assertArrayEquals(floatArrayOf(1.5f), downmixToMono(floatArrayOf(1f, 2f, 9f), 2), 0f)
        assertArrayEquals(floatArrayOf(1f, 2f), downmixToMono(floatArrayOf(1f, 2f), 1), 0f)
    }

    @Test
    fun resamplingKeepsTheExactRateRatio() {
        val rates = listOf(8_000, 16_000, 22_050, 44_100, 48_000)
        runBlocking {
            checkAll(
                Arb.list(Arb.float(-1f, 1f), 0..2_000),
                Arb.int(0 until rates.size),
                Arb.int(0 until rates.size),
            ) { values, fromIndex, toIndex ->
                val input = values.filter { it.isFinite() }.toFloatArray()
                val output = resampleMono(input, rates[fromIndex], rates[toIndex])
                val expected = input.size.toDouble() * rates[toIndex] / rates[fromIndex]
                assertTrue(
                    "length ${output.size} for $expected",
                    abs(output.size - expected) <= 1.0,
                )
                assertTrue(output.all { it.isFinite() })
            }
        }
        assertArrayEquals(FloatArray(0), resampleMono(FloatArray(0), 44_100, 16_000), 0f)
        assertArrayEquals(floatArrayOf(0.25f, -0.5f), resampleMono(floatArrayOf(0.25f, -0.5f), 16_000, 16_000), 0f)
        val constant = FloatArray(4_800) { 0.5f }
        val downsampled = resampleMono(constant, 48_000, 16_000)
        assertEquals(1_600, downsampled.size)
        assertTrue(downsampled.all { abs(it - 0.5f) < 1e-4f })
    }

    @OptIn(ExperimentalKotest::class)
    @Test
    fun streamingResamplerMatchesTheReferenceForAnyChunking() {
        val rates = listOf(8_000, 22_050, 44_100, 48_000)
        runBlocking {
            checkAll(
                PropTestConfig(iterations = 120, seed = 20_260_819L),
                Arb.list(Arb.float(-1f, 1f), 0..2_000),
                Arb.int(0 until rates.size),
                Arb.list(Arb.int(0..64), 0..40),
            ) { values, rateIndex, cuts ->
                val input = values.filter { it.isFinite() }.toFloatArray()
                val from = rates[rateIndex]
                val expected = resampleMono(input, from, 16_000)
                val out = FloatArray(expected.size + 1)
                val resampler = StreamingResampler(from, 16_000, out)
                var cursor = 0
                var cutIndex = 0
                while (cursor < input.size) {
                    val size = if (cutIndex < cuts.size) cuts[cutIndex++] else input.size
                    val end = minOf(cursor + size, input.size)
                    val chunk = input.copyOfRange(cursor, end)
                    resampler.push(chunk, chunk.size)
                    cursor = end
                }
                resampler.finish()
                assertEquals(expected.size, resampler.written)
                assertArrayEquals(expected, out.copyOf(resampler.written), 0f)
            }
        }
    }
}
