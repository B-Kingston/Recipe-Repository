package com.reciperepository.app.media.engine.ocr

import android.graphics.Bitmap
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.reciperepository.app.media.evidence.OcrFrameResult
import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * On-device Latin text recognition with ML Kit's bundled model. Each frame
 * yields the same reading shape as pi/local-media.py: rows merged from word
 * boxes, a mean confidence per row, and the server's low-score, script and
 * lone-word gates.
 */
class TextRecognizer : Closeable {

    private val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun recognize(bitmap: Bitmap, warnings: MutableList<String>): OcrFrameResult =
        try {
            val result = client.process(InputImage.fromBitmap(bitmap, 0)).await()
            val elements = result.textBlocks
                .flatMap { it.lines }
                .flatMap { it.elements }
                .mapIndexed { index, element ->
                    val box = element.boundingBox
                    OcrElement(
                        text = element.text,
                        box = if (box == null) {
                            // A missing box keeps the element's input order but
                            // can never merge into a row, as the server does.
                            OcrBox(left = 0.0, top = index * 2.0, right = 0.0, bottom = index * 2.0)
                        } else {
                            OcrBox(
                                left = box.left.toDouble(),
                                top = box.top.toDouble(),
                                right = box.right.toDouble(),
                                bottom = box.bottom.toDouble(),
                            )
                        },
                        score = element.confidence.takeIf { it > 0f }?.toDouble()?.let(::calibrateMlKitScore),
                    )
                }
            if (elements.isEmpty()) skippedFrameResult() else buildFrameResult(elements)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            warnings += "On-screen text reading was unavailable: ${error.message ?: "ML Kit failed"}"
            skippedFrameResult()
        }

    override fun close() {
        client.close()
    }
}

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { result -> if (continuation.isActive) continuation.resume(result) }
    addOnFailureListener { error -> if (continuation.isActive) continuation.resumeWithException(error) }
    addOnCanceledListener { continuation.cancel() }
}
