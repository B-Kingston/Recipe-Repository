package com.reciperepository.app.media.evidence

import com.reciperepository.app.domain.Source
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Post-description and post-title cap (media.rs `DESCRIPTION_MAX_CHARS`). */
internal const val DESCRIPTION_MAX_CHARS: Int = 20_000

/** Flat-transcript cap (media.rs `TRANSCRIPT_MAX_CHARS`). */
internal const val TRANSCRIPT_MAX_CHARS: Int = 24_000

/** On-screen-text cap for one video (media.rs `OCR_MAX_CHARS`). */
internal const val OCR_MAX_CHARS: Int = 60_000

/** One timed stretch of speech from the transcription helper (media.rs `TranscriptSegment`). */
@Serializable
data class TranscriptSegment(
    @SerialName("start_seconds") val startSeconds: Double = 0.0,
    @SerialName("end_seconds") val endSeconds: Double = 0.0,
    val text: String = "",
)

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
        title = title.trimWhitespace().ifEmpty { "Social recipe video" },
        url = sourceUrl,
    )

    companion object {
        /**
         * Builds the evidence from the channels the extractor collected, bounding
         * every free-text field to the server's caps: the title and description to
         * 20,000 characters, the transcript to 24,000, and the OCR cards to 60,000.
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
            val segments = transcriptSegments.cappedByCharacters(TRANSCRIPT_MAX_CHARS) { it.text }
            val transcript = boundedText(segments.joinToString(" ") { it.text.trimWhitespace() }, TRANSCRIPT_MAX_CHARS)
            return MediaEvidence(
                sourceUrl = sourceUrl,
                title = boundedTitle,
                description = boundedDescription,
                durationSeconds = durationSeconds,
                audioTranscript = transcript,
                audioSegments = segments,
                ocr = ocr.cappedByCharacters(OCR_MAX_CHARS) { it.text },
                warnings = warnings,
                cleanedRecipeText = "",
            )
        }
    }
}

/** Keeps whole items while their combined text stays within [max]. */
private fun <T> List<T>.cappedByCharacters(max: Int, text: (T) -> String): List<T> {
    val kept = mutableListOf<T>()
    var characters = 0
    for (item in this) {
        val length = text(item).codePointCount()
        if (characters + length > max) break
        kept += item
        characters += length
    }
    return kept
}
