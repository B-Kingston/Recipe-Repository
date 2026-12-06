package com.reciperepository.app.media.engine.stt

import com.reciperepository.app.media.evidence.TranscriptSegment
import java.io.Closeable

/**
 * Turns 16 kHz mono audio into timed speech segments. The implementation is
 * kept behind this interface so no sherpa-onnx class is touched unless speech
 * recognition is actually used.
 */
interface SpeechToText : Closeable {
    suspend fun transcribe(samples: FloatArray, warnings: MutableList<String>): List<TranscriptSegment>
}
