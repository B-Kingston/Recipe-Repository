package com.reciperepository.app.media.evidence

import com.reciperepository.app.domain.charCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPromptsTest {
    private fun segment(start: Double, text: String) = TranscriptSegment(start, start + 3.0, text)

    private fun evidence(segments: List<TranscriptSegment>) = MediaEvidence(
        sourceUrl = "https://www.instagram.com/p/ABC/",
        title = "Pasta",
        description = "Caption",
        durationSeconds = 34,
        audioTranscript = "chop the onions then add two tablespoons of oil",
        audioSegments = segments,
        ocr = listOf(OcrSnippet(4, "2 tbsp oil / 1 onion")),
        warnings = emptyList(),
    )

    @Test
    fun prompts_and_evidence_assembly_match_the_server() {
        val spoken = evidence(
            listOf(
                segment(0.4, "chop the onions"),
                segment(5.9, "  "),
                segment(6.2, "then add two tablespoons of oil"),
            ),
        )
        val prompt = cleanerPrompt(spoken)
        assertTrue(prompt.contains("[0s] chop the onions\n[6s] then add two tablespoons of oil"))
        assertTrue(prompt.contains("each [Ns] line starts N seconds into the video"))
        assertFalse("the flat transcript is replaced, not repeated", prompt.contains("chop the onions then add"))
        assertTrue(prompt.contains("Do not invent missing facts."))

        val flat = cleanerPrompt(evidence(emptyList()))
        assertTrue(flat.contains("separates the lines of one card"))
        assertTrue(flat.contains("[4s] 2 tbsp oil / 1 onion"))
        assertTrue(flat.contains("chop the onions then add two tablespoons of oil"))
        assertFalse(flat.contains("each [Ns] line starts"))
        assertTrue(cleanerPrompt(evidence(listOf(segment(1.0, " ")))).contains("chop the onions then add"))
        assertTrue(
            cleanerPrompt(evidence(emptyList()).copy(audioTranscript = ""))
                .contains("(untrusted Whisper output):\n[none]"),
        )
        assertNull(timedTranscript(listOf(segment(0.0, "  "))))

        val raw = evidence(emptyList()).copy(
            description = "Rambling caption that must not reach the recipe model",
            audioTranscript = "Rambling transcript that must not reach the recipe model",
            ocr = listOf(OcrSnippet(4, "Rambling OCR")),
            cleanedRecipeText = "Ingredients:\n- 2 tbsp oil\nMethod:\n- Fry the aromatics",
        )
        val recipe = recipePrompt(raw, "Use metric measurements")
        assertTrue(recipe.contains("CLEANED RECIPE-ONLY VIDEO EVIDENCE"))
        assertTrue(recipe.contains("2 tbsp oil"))
        assertFalse(recipe.contains("Rambling"))
        assertTrue(recipe.contains("Use metric measurements"))
        assertTrue(recipe.contains("can be incomplete"))
        assertTrue(recipe.contains("cooking knowledge"))
        assertTrue(recipe.contains("if you have a web search tool"))
        assertFalse(recipe.contains("web_search"))
        assertFalse(recipe.contains("recipe description"))
        assertFalse(recipePrompt(raw, "   ").contains("USER'S ADDITIONAL CONTEXT"))

        val longSegments = (1..3).map { TranscriptSegment(it * 10.0, it * 10.0 + 5.0, "word ".repeat(2_000)) }
        val assembled = MediaEvidence.assemble(
            sourceUrl = "https://www.instagram.com/p/ABC/",
            title = "   ",
            description = "🍳".repeat(DESCRIPTION_MAX_CHARS + 5),
            durationSeconds = 42,
            transcriptSegments = longSegments,
            ocr = (1..4).map { OcrSnippet(it.toLong(), "x".repeat(25_000)) },
            warnings = listOf("No local audio transcript was available; the draft uses the description and OCR."),
        )
        assertEquals("Social recipe video", assembled.title)
        assertEquals("Social recipe video", assembled.source().title)
        assertEquals("https://www.instagram.com/p/ABC/", assembled.source().url)
        assertEquals(DESCRIPTION_MAX_CHARS + 1, assembled.description.charCount())
        assertTrue(assembled.description.endsWith("…"))
        assertEquals(2, assembled.audioSegments.size)
        assertEquals(19_999, assembled.audioTranscript.charCount())
        // The card that crosses 60,000 is kept, then emission stops: exactly the
        // server's collapse, so the bound is the cap plus one card.
        assertEquals(3, assembled.ocr.size)
        val ocrCharacters = assembled.ocr.sumOf { it.text.charCount() }
        assertTrue(ocrCharacters > OCR_MAX_CHARS)
        assertTrue(ocrCharacters <= OCR_MAX_CHARS + assembled.ocr.maxOf { it.text.charCount() })
        assertEquals(42L, assembled.durationSeconds)
        assertEquals("", assembled.cleanedRecipeText)
        assertEquals(1, assembled.warnings.size)
    }
}
