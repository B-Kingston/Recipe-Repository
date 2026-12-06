package com.reciperepository.app.media.engine.audio

import kotlin.math.roundToInt

/**
 * Converts interleaved PCM frames to mono by averaging channels, frame by
 * frame. A trailing partial frame is ignored.
 */
internal fun downmixToMono(interleaved: FloatArray, channels: Int): FloatArray {
    require(channels >= 1) { "channel count must be positive" }
    if (channels == 1) return interleaved.copyOf()
    val frames = interleaved.size / channels
    val mono = FloatArray(frames)
    for (frame in 0 until frames) {
        var sum = 0f
        val start = frame * channels
        for (channel in 0 until channels) sum += interleaved[start + channel]
        mono[frame] = sum / channels
    }
    return mono
}

/**
 * Resamples mono audio between sample rates.
 *
 * Downsampling averages every source sample that falls into the destination
 * sample's window, which is a cheap anti-alias filter; upsampling interpolates
 * linearly. The output length always rounds the exact rate ratio to the
 * nearest sample.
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
