package com.reciperepository.app.domain

import io.kotest.property.Arb
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipePromptsTest {

    @Test
    fun promptsCarryTheSearchPostureAndSharedRules() {
        val off = recipePrompt("sys", SearchMode.Off)
        assertTrue(off.startsWith("sys\n\n"))
        assertTrue(off.contains("Use an empty sources array."))
        assertTrue(recipePrompt("sys", SearchMode.Grounded).contains("Research before preparing the recipe."))
        val gapFill = recipePrompt("sys", SearchMode.GapFill)
        assertTrue(gapFill.contains("available but not required"))
        assertTrue(gapFill.contains("imported social video"))
        assertEquals(off, recipePrompt("sys"))

        assertEquals(SearchMode.Off, generationSearchMode(searchEnabled = false, evidence = true))
        assertEquals(SearchMode.Off, generationSearchMode(searchEnabled = false, evidence = false))
        assertEquals(SearchMode.GapFill, generationSearchMode(searchEnabled = true, evidence = true))
        assertEquals(SearchMode.Grounded, generationSearchMode(searchEnabled = true, evidence = false))

        assertEquals(EVIDENCE_RECIPE_PROMPT, systemRecipePrompt(evidence = true, SearchMode.GapFill))
        assertEquals(GROUNDED_RECIPE_PROMPT, systemRecipePrompt(evidence = false, SearchMode.Grounded))
        assertEquals(RECIPE_PROMPT, systemRecipePrompt(evidence = false, SearchMode.Off))
        val offline = systemRecipePrompt(evidence = true, SearchMode.Off)
        assertEquals(EVIDENCE_OFFLINE_RECIPE_PROMPT, offline)
        assertTrue(offline.contains("imported social-video evidence"))
        assertFalse(offline.contains("web_search"))
        assertFalse(retryGuidance(evidence = true, SearchMode.Off).contains("web_search"))
        assertTrue(retryGuidance(evidence = true, SearchMode.GapFill).contains("gap the video evidence leaves open"))
        assertTrue(retryGuidance(evidence = false, SearchMode.Grounded).contains("cite only web_search result URLs"))
        assertFalse(SearchMode.GapFill.requiresSources)
        assertTrue(SearchMode.Grounded.requiresSources)
        assertEquals("gapfill", SearchMode.GapFill.wire)
        assertEquals("off", SearchMode.Off.wire)

        for (prompt in listOf(RECIPE_PROMPT, GROUNDED_RECIPE_PROMPT, EVIDENCE_RECIPE_PROMPT, EVIDENCE_OFFLINE_RECIPE_PROMPT)) {
            assertTrue(prompt.contains("Return one complete recipe, not a patch."))
            assertTrue(prompt.contains("Keep total timings consistent."))
            assertTrue(prompt.contains("\"egg free\""))
        }

        assertEquals(SearchMode.Grounded, endpointSearchMode("openai", "https://api.openai.com/v1/", SearchMode.Grounded))
        assertEquals(SearchMode.Off, endpointSearchMode("openai", "https://proxy.example/v1", SearchMode.Grounded))
        assertEquals(SearchMode.GapFill, endpointSearchMode("anthropic", "https://api.anthropic.com", SearchMode.GapFill))
        assertEquals(SearchMode.Off, endpointSearchMode("openai-compatible", "https://api.openai.com/v1", SearchMode.Grounded))

        assertTrue(measurementRule("metric")!!.contains("°C"))
        assertTrue(measurementRule("imperial")!!.contains("°F"))
        assertNull(measurementRule("source"))
        assertTrue(generationSystemPrompt(evidence = true, SearchMode.Off, "imperial").contains("\n- Units: write every ingredient"))

        assertTrue(CHAT_SYSTEM_PROMPT.contains("You are the cooking assistant inside a recipe app."))
        assertTrue(CHAT_SYSTEM_PROMPT.contains("call the answer tool once, last"))
        assertTrue(HOSTED_SEARCH_PROMPT.startsWith("You look things up on the web for a cooking assistant."))
    }

    /** The chat prompts are tuned too; hashes are of src/ai.rs and pi/recipe-worker.ts. */
    @Test
    fun theChatPromptsAreCopiedVerbatim() {
        fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("d8ec5f5c32037afd90055f91754a0ae736106b0b979e423ff4983b458613ac0a", sha256(CHAT_SYSTEM_PROMPT))
        assertEquals("f2d029e117b77415f6e3af14687ff32b8f264beabdc61328a5ad58102fbf346e", sha256(HOSTED_SEARCH_PROMPT))
    }

    @Test
    fun effortAndEndpointSearchSettingsAreChecked() {
        assertEquals(ReasoningEffort.Low, normalizeEffort(null))
        assertEquals(ReasoningEffort.Low, normalizeEffort("  "))
        assertEquals(ReasoningEffort.Medium, normalizeEffort(" MEDIUM "))
        assertEquals(ReasoningEffort.XHigh, normalizeEffort("xhigh"))
        val error = runCatching { normalizeEffort("turbo") }.exceptionOrNull()
        assertTrue(error is AppError.BadRequest)
        assertEquals("Invalid reasoningEffort: turbo", error?.message)
    }

    @Test
    fun cleanerEvidenceKeepsOnlyTheKnownRecipeFields() {
        val fenced = """```json
{"title":"Chilli tofu","ingredients":[{"quantity":"200","unit":"g","name":"tofu"},"1 tbsp oil"],"steps":["Crisp the tofu"],"timings":["Fry for 5 minutes"],"relevant_notes":["Serve hot"],"rambling":"Follow me for more recipes"}
```"""
        assertEquals(
            "Dish: Chilli tofu\nIngredients:\n- 200 g tofu\n- 1 tbsp oil\nMethod:\n1. Crisp the tofu\n" +
                "Timings and temperatures:\n- Fry for 5 minutes\nRelevant recipe notes:\n- Serve hot",
            cleanedEvidence(fenced).getOrThrow(),
        )
        val objectJson = """{"title":"Soup","steps":["Simmer {gently}"]}"""
        assertEquals(
            "Dish: Soup\nMethod:\n1. Simmer {gently}",
            cleanedEvidence("Here it is: $objectJson (see {ref})").getOrThrow(),
        )
        assertTrue(cleanedEvidence("""{"title":"Only a title"}""").isFailure)
        assertTrue(formatRecipeEvidence(AppJson.parseToJsonElement("[]")).isFailure)
    }

    @Test
    fun claimedSourcesAreGroundedAgainstSearchCitations() {
        val citations = mapOf("https://example.com/a" to "A", "https://example.com/b" to "B")
        val claimed = AppJson.parseToJsonElement(
            """[{"title":"A","url":"https://example.com/a"},{"title":"B","url":"https://example.com/b/"},{"title":"Uncited","url":"https://example.com/c"},{"title":"Dup","url":"https://example.com/a"}]""",
        )
        assertEquals(
            listOf(Source("A", "https://example.com/a"), Source("B", "https://example.com/b")),
            verifiedSources(claimed, citations, acceptUnverifiable = true),
        )
        assertEquals(
            emptyList<Source>(),
            verifiedSources(
                AppJson.parseToJsonElement("""[{"title":"Hallucinated","url":"https://example.net/x"}]"""),
                mapOf("https://example.com/a" to "A"),
                acceptUnverifiable = true,
            ),
        )
        val unverified = AppJson.parseToJsonElement(
            """[{"title":"A","url":"https://example.com/a"},{"title":"","url":"http://example.org/b"},{"title":"Bad scheme","url":"ftp://example.com/c"},{"title":"Dup","url":"https://example.com/a"}]""",
        )
        assertEquals(
            listOf(Source("A", "https://example.com/a"), Source("http://example.org/b", "http://example.org/b")),
            verifiedSources(unverified, emptyMap(), acceptUnverifiable = true),
        )
        assertEquals(emptyList<Source>(), verifiedSources(unverified, emptyMap(), acceptUnverifiable = false))
    }

    @Test
    fun arbitraryModelOutputNeverThrows() {
        runBlocking {
            checkAll(Arb.string()) { text ->
                cleanedEvidence(text)
            }
        }
        verifiedSources(AppJson.parseToJsonElement("[]"), emptyMap(), acceptUnverifiable = true)
        formatRecipeEvidence(JsonObject(emptyMap()))
    }
}
