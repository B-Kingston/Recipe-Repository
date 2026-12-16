package com.reciperepository.app.domain

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeneratedValidationTest {

    private fun toast(): GeneratedRecipe = GeneratedRecipe(
        title = "Toast",
        plateName = "Toast",
        description = "",
        prepMinutes = 1,
        cookMinutes = 3,
        servings = 1,
        ingredients = listOf(Ingredient("bread", "1", "slice")),
        steps = listOf(
            GeneratedStep(text = "Heat pan.", chartLabel = "heat pan"),
            GeneratedStep(
                text = "Toast until golden.",
                chartLabel = "toast bread",
                timerSeconds = 180,
                ingredientUses = listOf(IngredientUse(0, "1 slice")),
                inputSteps = listOf(0),
                ingredients = listOf("1 slice bread"),
            ),
        ),
    )

    @Test
    fun theReferenceRecipeAndItsFlawsValidateAsTheServerExpects() {
        assertTrue(validateGenerated(toast()))
        assertFalse(validateGenerated(toast().copy(title = " ")))
        assertFalse(validateGenerated(toast().copy(ingredients = listOf(Ingredient("  ", "1", "slice")))))
        assertFalse(
            validateGenerated(
                toast().copy(steps = toast().steps.mapIndexed { index, step -> if (index == 1) step.copy(timerSeconds = 8 * 24 * 60L * 60L) else step }),
            ),
        )
        assertFalse(validateGenerated(toast().copy(steps = List(101) { toast().steps[0] })))

        // Every step needs its chart label; normalize refuses such a recipe so the retry runs.
        val unlabelled = toast().copy(steps = toast().steps.map { it.copy(chartLabel = "") })
        assertTrue(normalizeGenerated(unlabelled).isFailure)

        // A branch is fine; a forward input reference or an unconsumed step is not.
        val branched = toast().copy(
            ingredients = toast().ingredients + Ingredient("butter", "1", "tbsp"),
            steps = toast().steps.mapIndexed { index, step ->
                if (index == 0) step.copy(ingredientUses = listOf(IngredientUse(0, "1 slice"), IngredientUse(1, "1 tbsp"))) else step
            },
        )
        assertTrue(validateGenerated(branched))
        assertFalse(validateGenerated(branched.copy(steps = branched.steps.mapIndexed { index, step -> if (index == 1) step.copy(inputSteps = listOf(1)) else step })))
        assertFalse(validateGenerated(branched.copy(steps = branched.steps.mapIndexed { index, step -> if (index == 1) step.copy(inputSteps = listOf(-1)) else step })))
        assertFalse(validateGenerated(toast().copy(steps = toast().steps.mapIndexed { index, step -> if (index == 1) step.copy(inputSteps = emptyList()) else step })))

        assertEquals(1, dedupeSources(listOf(Source("A", "https://example.com"), Source("A", "https://example.com"), Source("X", "javascript:alert(1)"))).size)
    }

    @Test
    fun generatedServingChoicesAreCenteredOnTheDefault() {
        val centered = normalizeGenerated(
            toast().copy(servings = 16, servingChoices = listOf(4, 8, 16, 24, 32)),
        ).getOrThrow()
        assertEquals(listOf(4L, 8L, 16L, 24L, 32L), centered.servingChoices)

        val missing = normalizeGenerated(toast().copy(servings = 16)).getOrThrow()
        assertEquals(listOf(4L, 8L, 16L, 24L, 32L), missing.servingChoices)

        val unbalanced = normalizeGenerated(
            toast().copy(servings = 16, servingChoices = listOf(1, 4, 8, 16, 20, 24, 32, 48)),
        ).getOrThrow()
        assertEquals(listOf(4L, 8L, 16L, 20L, 24L), unbalanced.servingChoices)
    }

    @Test
    fun normalizationStripsMarkdownAndRebuildsIngredientLines() {
        val recipe = toast().copy(
            plateName = "  Banana   bread ",
            description = "Garlic prep is inferred. ([pbs.org](https://www.pbs.org/food/rice?utm_source=openai))",
        )
        val normalized = normalizeGenerated(recipe).getOrThrow()
        assertEquals("Banana bread", normalized.plateName)
        assertEquals("Garlic prep is inferred.", normalized.description)
        assertEquals(listOf("1 slice bread"), normalized.steps[1].ingredients)

        assertEquals(
            "Garlic prep is inferred.",
            stripMarkdownLinks("Garlic prep is inferred. ([pbs.org](https://www.pbs.org/food/rice?utm_source=openai))"),
        )
        assertEquals(
            "See this guide (2 min) [a] b",
            stripMarkdownLinks("See [this guide](https://example.com) (2 min) [a] b"),
        )
        assertEquals("Unclosed [x](http", stripMarkdownLinks("Unclosed [x](http"))

        val schema = recipeSchema()
        val required = schema["required"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(
            required.contains("ingredients") &&
                required.contains("steps") &&
                required.contains("servingChoices"),
        )
        assertEquals(
            "boolean",
            schema["properties"]!!.jsonObject["ingredients"]!!.jsonObject["items"]!!.jsonObject["properties"]!!
                .jsonObject["optional"]!!.jsonObject["type"]!!.jsonPrimitive.content,
        )
    }

    /** The tuned generation prompts must stay byte-for-byte the server's; hashes are of src/ai.rs's constants. */
    @Test
    fun theGenerationPromptsAreCopiedVerbatim() {
        fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("bc0de74f7dc62ddd88ae8f276519da82d02e813fa3ca19d945bbb631823017cb", sha256(RECIPE_PROMPT))
        assertEquals("ede012a386237eafebaa7fcc718b7cded29758f2a19cbe56f36b2ac3918d2cab", sha256(GROUNDED_RECIPE_PROMPT))
        assertEquals("a49d3b7a0f5f1bac64d9086b4bef1a268993f71355ee882992c64110715d627a", sha256(EVIDENCE_RECIPE_PROMPT))
        assertEquals("d00fb962a4cfdbca67cd4af2acced00e6d8edd013d7c3d0469da5ea7729de8c2", sha256(EVIDENCE_OFFLINE_RECIPE_PROMPT))
        assertEquals("10a81e9c49cf6817166053228668cd94bfac33aaaff901092dff78c04bc70d14", sha256(recipeSchemaJson()))
        assertEquals(
            "04aa13ea762c857797b6c692f620c253ef76013e2e027e60587d16a4c0fb6818",
            sha256(generationSystemPrompt(evidence = false, SearchMode.Grounded, measurement = "metric")),
        )
    }

    @Test
    fun markdownStrippingIsIdempotentAndNeverThrows() {
        runBlocking {
            checkAll(Arb.string()) { text ->
                val once = stripMarkdownLinks(text)
                assertEquals(once, stripMarkdownLinks(once))
            }
        }
    }

    @Test
    fun arbitraryDecodedRecipesNeverBreakValidationOrNormalization() {
        runBlocking {
            checkAll(
                Arb.string(),
                Arb.int(2..8),
                Arb.list(Arb.string(), 0..5),
                Arb.list(Arb.int(-3..10), 0..8),
                Arb.long(-10, 1_000_000),
            ) { title, stepCount, names, references, timer ->
                val ingredients = names.map { Ingredient(it, "", "", false) }
                val steps = (0 until stepCount).map { index ->
                    GeneratedStep(
                        text = title,
                        chartLabel = title,
                        timerSeconds = timer,
                        ingredientUses = references.map { IngredientUse(it, title) },
                        inputSteps = references + index,
                    )
                }
                val recipe = GeneratedRecipe(title, "", title, timer, timer, timer, ingredients, steps)
                validateGenerated(recipe)
                normalizeGenerated(recipe)
            }
        }
    }
}
