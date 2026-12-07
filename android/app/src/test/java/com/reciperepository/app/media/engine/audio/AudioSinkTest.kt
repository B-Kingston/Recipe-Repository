package com.reciperepository.app.media.engine.audio

import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSinkTest {

    /**
     * The R-002 overflow: PTS-less segments at different rates share one
     * track-wide 300 s budget, so the extra time is dropped instead of
     * overrunning the destination and losing all audio.
     */
    @Test
    fun ptsLessSegmentsShareOneBudget() {
        val sink = AudioDecoder.AudioSink()
        sink.format(48_000, 2)
        sink.pushSeconds(seconds = 200, rate = 48_000, channels = 2)
        sink.format(44_100, 1)
        sink.pushSeconds(seconds = 200, rate = 44_100, channels = 1)
        sink.format(48_000, 2)
        sink.pushSeconds(seconds = 50, rate = 48_000, channels = 2)

        val output = sink.finish()

        assertTrue("decoded ${output.size} samples", output.size in 4_799_000..4_801_000)
    }

    /**
     * Priming samples carry a negative PTS and must not shorten the output:
     * the first 1024 frames are dropped without using budget, and the 1 s of
     * real audio after them resamples to 16,000 samples.
     */
    @Test
    fun primingIsDroppedAndDoesNotUseTheBudget() {
        val sink = AudioDecoder.AudioSink()
        sink.format(48_000, 1)
        sink.push(FloatArray(1_024) { 1f }, 1_024, -21_333)
        sink.push(FloatArray(48_000) { 0.5f }, 48_000, 0)

        val output = sink.finish()

        assertTrue("decoded ${output.size} samples", output.size in 15_998..16_002)
        assertTrue("priming leaked into ${output[8]}", output[8] < 0.75f)
    }

    private fun AudioDecoder.AudioSink.pushSeconds(seconds: Int, rate: Int, channels: Int) {
        val chunk = FloatArray(CHUNK_FRAMES * channels)
        var remaining = seconds.toLong() * rate
        while (remaining > 0) {
            val frames = minOf(remaining, CHUNK_FRAMES.toLong()).toInt()
            push(chunk, frames * channels)
            remaining -= frames
        }
    }

    private companion object {
        const val CHUNK_FRAMES = 4_800
    }
}
