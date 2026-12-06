package com.reciperepository.app.media.engine.audio

import kotlin.math.roundToInt

/**
 * Converts interleaved PCM frames to mono by averaging channels, frame by
 * frame. A trailing partial frame is ignored.
 */
internal fun downmixToMono(interleaved: FloatArray, channels: Int): FloatArray {
    require(channels >= 1) { "channel count must be positive" }
    val frames = interleaved.size / channels
    val mono = FloatArray(frames)
    downmixInto(interleaved, frames, channels, mono)
    return mono
}

/** [downmixToMono] into an existing buffer; [frames] must fit in both arrays. */
internal fun downmixInto(interleaved: FloatArray, frames: Int, channels: Int, mono: FloatArray) {
    require(channels >= 1) { "channel count must be positive" }
    require(frames >= 0) { "frame count must not be negative" }
    require(frames <= mono.size) { "the mono buffer is too small" }
    require(frames.toLong() * channels <= interleaved.size.toLong()) { "the interleaved buffer is too small" }
    for (frame in 0 until frames) {
        var sum = 0f
        val start = frame * channels
        for (channel in 0 until channels) sum += interleaved[start + channel]
        mono[frame] = sum / channels
    }
}

/**
 * Resamples mono audio between sample rates.
 *
 * Downsampling averages every source sample that falls into the destination
 * sample's window, which is a cheap anti-alias filter; upsampling interpolates
 * linearly. The output length always rounds the exact rate ratio to the
 * nearest sample.
 *
 * This is the reference implementation: [StreamingResampler] must produce the
 * same samples for the same input without holding the whole track.
 */
internal fun resampleMono(input: FloatArray, fromHz: Int, toHz: Int): FloatArray {
    require(fromHz > 0 && toHz > 0) { "sample rates must be positive" }
    if (input.isEmpty()) return FloatArray(0)
    if (fromHz == toHz) return input.copyOf()
    val outputLength = (input.size.toDouble() * toHz / fromHz).roundToInt()
    if (outputLength == 0) return FloatArray(0)
    val output = FloatArray(outputLength)
    val ratio = fromHz.toDouble() / toHz
    if (toHz < fromHz) {
        for (index in 0 until outputLength) {
            val start = (index * ratio).toInt().coerceAtMost(input.size - 1)
            val end = ((index + 1) * ratio).toInt().coerceAtMost(input.size)
            var sum = 0f
            var count = 0
            for (sample in start until maxOf(end, start + 1)) {
                sum += input[sample]
                count++
            }
            output[index] = if (count == 0) 0f else sum / count
        }
    } else {
        for (index in 0 until outputLength) {
            val position = index * ratio
            val left = position.toInt().coerceAtMost(input.size - 1)
            val right = minOf(left + 1, input.size - 1)
            val fraction = (position - left).toFloat()
            output[index] = input[left] * (1f - fraction) + input[right] * fraction
        }
    }
    return output
}

/**
 * The streaming form of [resampleMono]: input arrives in arbitrary chunks and
 * is written straight into [out], starting at [offset]. [written] is the
 * absolute end index in [out]; call [finish] once the input has ended.
 *
 * A small carry buffer holds only the samples the next output window still
 * needs, so a long track never sits in memory.
 */
internal class StreamingResampler(
    private val fromHz: Int,
    private val toHz: Int,
    private val out: FloatArray,
    private val offset: Int = 0,
) {
    private val ratio = fromHz.toDouble() / toHz
    private val downsampling = toHz < fromHz
    private var pending = FloatArray(0)
    private var pendingCount = 0
    private var base = 0L
    private var received = 0L
    private var emitted = 0
    private var finished = false
    private var outputLength = 0

    /** The absolute end index of the samples written into [out]. */
    val written: Int get() = offset + emitted

    init {
        require(fromHz > 0 && toHz > 0) { "sample rates must be positive" }
        require(offset in 0..out.size) { "offset is outside the output buffer" }
    }

    fun push(mono: FloatArray, count: Int) {
        require(!finished) { "the resampler is already finished" }
        require(count in 0..mono.size) { "count is outside the input buffer" }
        if (count == 0) return
        append(mono, count)
        drain(final = false)
        compact()
    }

    fun finish() {
        if (finished) return
        finished = true
        outputLength = if (received == 0L) {
            0
        } else {
            (received.toDouble() * toHz / fromHz).roundToInt()
        }
        drain(final = true)
        compact()
    }

    private fun drain(final: Boolean) {
        if (received == 0L) return
        while (true) {
            if (final && emitted >= outputLength) return
            // Before the end, stop at a full buffer instead of overrunning it;
            // the cap in AudioDecoder makes this unreachable in practice.
            if (!final && offset + emitted >= out.size) return
            // A rounded-down length can discard a final partial window, so a
            // sample is only safe once the input's length would already keep it.
            val knownLength = (received.toDouble() * toHz / fromHz).roundToInt()
            if (emitted >= knownLength) return
            val position = emitted * ratio
            if (downsampling) {
                val end = ((emitted + 1) * ratio).toInt()
                if (!final && end.toLong() > received) return
                val start = minOf(position.toInt().toLong(), received - 1)
                val stop = maxOf(minOf(end.toLong(), received), start + 1)
                var sum = 0f
                var count = 0
                var index = start
                while (index < stop) {
                    sum += sample(index)
                    count++
                    index++
                }
                write(if (count == 0) 0f else sum / count)
            } else {
                val rawLeft = position.toInt()
                val left = minOf(rawLeft.toLong(), received - 1)
                // A sample needs its right-hand neighbour; wait for it, or for
                // finish() to clamp the last output exactly as resampleMono does.
                if (!final && left + 1 >= received) return
                val right = minOf(left + 1, received - 1)
                val fraction = (position - left).toFloat()
                write(sample(left) * (1f - fraction) + sample(right) * fraction)
            }
            emitted++
        }
    }

    private fun write(value: Float) {
        val index = offset + emitted
        check(index in out.indices) { "the output buffer is full" }
        out[index] = value
    }

    private fun sample(index: Long): Float {
        val position = index - base
        check(position in 0 until pendingCount.toLong()) { "sample is outside the carry buffer" }
        return pending[position.toInt()]
    }

    private fun append(mono: FloatArray, count: Int) {
        val needed = pendingCount + count
        if (needed > pending.size) {
            var capacity = maxOf(16, pending.size * 2)
            while (capacity < needed) capacity *= 2
            pending = pending.copyOf(capacity)
        }
        mono.copyInto(pending, pendingCount, 0, count)
        pendingCount = needed
        received += count
    }

    private fun compact() {
        val consumed = if (finished && emitted >= outputLength) {
            received
        } else {
            minOf((emitted * ratio).toLong(), received)
        }
        if (consumed <= base) return
        val drop = (consumed - base).toInt()
        if (drop >= pendingCount) {
            pendingCount = 0
        } else {
            pending.copyInto(pending, 0, drop, pendingCount)
            pendingCount -= drop
        }
        base = consumed
    }
}
