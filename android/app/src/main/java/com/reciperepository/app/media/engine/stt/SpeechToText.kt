package com.reciperepository.app.media.engine.stt

import java.io.Closeable

/** One timed stretch of speech, the shape of the server's transcript segments. */
data class TranscriptSegment(val startSeconds: Double, val endSeconds: Double, val text: String)

/**
 * Turns 16 kHz mono audio into timed speech segments. The implementation is
 * kept behind this interface so no sherpa-onnx class is touched unless speech
 * recognition is actually used.
 */
interface SpeechToText : Closeable {
    suspend fun transcribe(samples: FloatArray, warnings: MutableList<String>): List<TranscriptSegment>
}
