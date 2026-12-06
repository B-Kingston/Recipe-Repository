package com.reciperepository.app.media.evidence

import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.charCount
import com.reciperepository.app.domain.trimUnicode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One clean on-screen card, first seen [timestampSeconds] into the video (media.rs `OcrSnippet`). */
@Serializable
data class OcrSnippet(
    @SerialName("timestamp_seconds") val timestampSeconds: Long,
    val text: String,
)

/**
 * Evidence collected from a public social video before the AI draft is generated
 * (media.rs `MediaEvidence`). Only this bounded text is kept; the video is not.
 */
@Serializable
data class MediaEvidence(
    @SerialName("source_url") val sourceUrl: String,
    val title: String,
    val description: String,
    @SerialName("duration_seconds") val durationSeconds: Long? = null,
    @SerialName("audio_transcript") val audioTranscript: String,
    @SerialName("audio_segments") val audioSegments: List<TranscriptSegment> = emptyList(),
    val ocr: List<OcrSnippet>,
    val warnings: List<String>,
    /** The cleaner's recipe-only text; empty until the cleaner has run. */
    @SerialName("cleaned_recipe_text") val cleanedRecipeText: String = "",
) {
    /** The post as a citable source, falling back to a generic title. */
    fun source(): Source = Source(
        title = title.trimUnicode().ifEmpty { "Social recipe video" },
        url = sourceUrl,
    )

    companion object {
        /**
         * Builds the evidence from the channels the extractor collected, bounding
         * every free-text field to the server's caps: the title and description to
         * 20,000 characters, the transcript to 24,000, and the OCR cards to 60,000.
         * As in the server's collapse, an OCR card that crosses the cap is kept and
         * the cards after it are dropped.
         */
        fun assemble(
            sourceUrl: String,
            title: String,
            description: String,
            durationSeconds: Long?,
            transcriptSegments: List<TranscriptSegment>,
            ocr: List<OcrSnippet>,
            warnings: List<String>,
        ): MediaEvidence {
            val boundedDescription = boundedText(description, DESCRIPTION_MAX_CHARS)
            val boundedTitle = boundedText(title, DESCRIPTION_MAX_CHARS).ifEmpty { "Social recipe video" }
            val segments = transcriptSegments.cappedBeforeExceeding(TRANSCRIPT_MAX_CHARS) { it.text }
            val transcript = boundedText(segments.joinToString(" ") { it.text.trimUnicode() }, TRANSCRIPT_MAX_CHARS)
            return MediaEvidence(
                sourceUrl = sourceUrl,
                title = boundedTitle,
                description = boundedDescription,
                durationSeconds = durationSeconds,
                audioTranscript = transcript,
                audioSegments = segments,
                ocr = ocr.cappedLikeCards(OCR_MAX_CHARS),
                warnings = warnings,
                cleanedRecipeText = "",
            )
        }
    }
}

/** The server's transcript cap: a segment that would cross [max] is not kept. */
private fun <T> List<T>.cappedBeforeExceeding(max: Int, text: (T) -> String): List<T> {
    val kept = mutableListOf<T>()
    var characters = 0
    for (item in this) {
        val length = text(item).charCount()
        if (characters + length > max) break
        kept += item
        characters += length
    }
    return kept
}

/** The server's OCR collapse: the card that crosses [max] is kept, then emission stops. */
private fun List<OcrSnippet>.cappedLikeCards(max: Int): List<OcrSnippet> {
    val kept = mutableListOf<OcrSnippet>()
    var characters = 0
    for (snippet in this) {
        if (characters >= max) break
        kept += snippet
        characters += snippet.text.charCount()
    }
    return kept
}
