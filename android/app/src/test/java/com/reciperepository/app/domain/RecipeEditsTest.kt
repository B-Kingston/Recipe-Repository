package com.reciperepository.app.domain

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeEditsTest {

    private fun shortbread(): RecipeSnapshot = RecipeSnapshot(
        title = "Shortbread",
        plateName = "",
        description = "Buttery.",
        servings = 12,
        prepMinutes = 15,
        cookMinutes = null,
        ingredients = listOf(
            SnapshotIngredient("butter", "200", "g", false),
            SnapshotIngredient("sugar", "100", "g", false),
            SnapshotIngredient("flour", "300", "g", false),
        ),
        steps = listOf(
            SnapshotStep("Cream the butter and sugar.", listOf("200 g butter", "100 g sugar")),
            SnapshotStep("Work in the flour.", listOf("300 g flour")),
            SnapshotStep("Bake at 160C for 25 minutes.", emptyList()),
        ),
    )

    private fun recipeDraft(): RecipeProposal = recipeDraft(shortbread())!!

    private fun run(draft: RecipeProposal, name: String, arguments: JsonObject): EditResult =
        runEditTool(draft, name, arguments)

    @Test
    fun theDraftRemembersWhereEachItemCameFrom() {
        val draft = recipeDraft()
        assertNull(draft.cookMinutes)
        assertEquals(listOf(0, 1, 2), draft.ingredients.map { it.from })
        assertEquals(listOf(0, 1, 2), draft.steps.map { it.from })
        assertNull(recipeDraft(shortbread().copy(title = " ")))
        assertTrue(EDIT_TOOLS.all { isEditTool(it.name) })
        assertFalse(isEditTool("recipe_notes"))
        assertEquals(
            listOf(
                "show_recipe", "change_details", "add_ingredient", "change_ingredient", "remove_ingredient",
                "move_ingredient", "add_step", "change_step", "remove_step", "move_step",
            ),
            EDIT_TOOLS.map { it.name },
        )
    }

    @Test
    fun theIngredientAndStepToolsMatchTheWorker() {
        val original = recipeDraft()
        var draft = original
        val added = run(
            draft,
            "add_ingredient",
            buildJsonObject {
                put("name", "salt")
                put("quantity", "1")
                put("unit", "pinch")
                put("position", 2)
            },
        )
        assertFalse(added.isError)
        assertTrue(added.output.contains("Added as ingredient 2."))
        assertTrue(added.output.contains("2. 1 pinch salt"))
        draft = added.proposal
        assertEquals(
            listOf(0 to "butter", null to "salt", 1 to "sugar", 2 to "flour"),
            draft.ingredients.map { it.from to it.name },
        )

        val changed = run(
            draft,
            "change_ingredient",
            buildJsonObject {
                put("ingredient", 1)
                put("quantity", "250")
                put("optional", true)
            },
        )
        assertEquals(ProposedIngredient(0, "butter", "250", "g", true), changed.proposal.ingredients[0])
        draft = changed.proposal
        draft = run(draft, "move_ingredient", buildJsonObject { put("ingredient", 4); put("to", 1) }).proposal
        assertEquals("flour", draft.ingredients[0].name)
        draft = run(draft, "remove_ingredient", buildJsonObject { put("ingredient", 4) }).proposal
        assertEquals(listOf("flour", "butter", "salt"), draft.ingredients.map { it.name })
        assertEquals(3, original.ingredients.size)
        val schema = EDIT_TOOLS.first { it.name == "change_ingredient" }.parameters
        assertEquals("object", (schema["type"] as JsonPrimitive).content)
        assertEquals(
            listOf("ingredient"),
            (schema["required"] as JsonArray).map { (it as JsonPrimitive).content },
        )
        val stepPosition = (EDIT_TOOLS.first { it.name == "change_step" }.parameters["properties"] as JsonObject)["step"] as JsonObject
        assertEquals("The step's number in the current method.", (stepPosition["description"] as JsonPrimitive).content)

        val stepAdded = run(
            draft,
            "add_step",
            buildJsonObject {
                put("text", "Chill for 30 minutes.")
                put("ingredients", buildJsonArray { add(JsonPrimitive(" ")); add(JsonPrimitive("1 egg")) })
                put("position", 3)
            },
        )
        draft = stepAdded.proposal
        assertEquals(ProposedStep(null, "Chill for 30 minutes.", listOf("1 egg")), draft.steps[2])
        val stepChanged = run(
            draft,
            "change_step",
            buildJsonObject {
                put("step", 1)
                put("ingredients", buildJsonArray { add(JsonPrimitive("250 g butter")); add(JsonPrimitive("100 g sugar")) })
            },
        )
        assertEquals(
            "Step 1 is now: Cream the butter and sugar. [uses: 250 g butter; 100 g sugar]",
            stepChanged.output,
        )
        draft = stepChanged.proposal
        assertEquals("Cream the butter and sugar.", draft.steps[0].text)
        draft = run(draft, "move_step", buildJsonObject { put("step", 4); put("to", 1) }).proposal
        assertEquals("Bake at 160C for 25 minutes.", draft.steps[0].text)
        draft = run(draft, "remove_step", buildJsonObject { put("step", 1) }).proposal
        assertEquals(listOf(0, 1, null), draft.steps.map { it.from })
    }

    @Test
    fun detailsAndReadOnlyCallsMatchTheWorker() {
        var draft = recipeDraft()
        val details = run(
            draft,
            "change_details",
            buildJsonObject {
                put("servings", 24)
                put("title", "Big shortbread")
            },
        )
        assertEquals("Changed title, servings.", details.output)
        draft = details.proposal
        assertEquals(24L, draft.servings)
        assertEquals(15L, draft.prepMinutes)
        assertTrue(run(draft, "change_details", buildJsonObject {}).isError)
        assertTrue(run(draft, "change_details", buildJsonObject { put("title", "  ") }).isError)
        assertEquals("Big shortbread", draft.title)

        val shown = run(draft, "show_recipe", buildJsonObject {})
        assertFalse(shown.isError)
        assertTrue(
            shown.output.startsWith(
                "Title: Big shortbread\nDescription: Buttery.\nServings: 24 · Prep: 15 min · Cook: not set\n\n" +
                    "Ingredients now:\n1. 200 g butter",
            ),
        )
        assertTrue(shown.output.contains("Method now:\n1. Cream the butter and sugar."))
        assertEquals(draft, shown.proposal)
        assertTrue(run(draft, "change_details", buildJsonObject {}).output.contains("call show_recipe.\nTitle: Big shortbread"))
    }

    @Test
    fun badNumbersAndEmptyTextLeaveTheCopyAlone() {
        val draft = recipeDraft()
        val missing = run(draft, "change_ingredient", buildJsonObject { put("ingredient", 9); put("quantity", "1") })
        assertTrue(missing.isError)
        assertTrue(missing.output.contains("There is no ingredient 9. Ingredients now:\n1. 200 g butter"))
        for (bad in listOf(
            "remove_step" to buildJsonObject { put("step", 0) },
            "move_step" to buildJsonObject { put("step", 1); put("to", 7) },
            "add_step" to buildJsonObject { put("text", " ") },
            "change_step" to buildJsonObject { put("step", 1) },
            "add_ingredient" to buildJsonObject { put("name", "") },
            "change_ingredient" to buildJsonObject { put("ingredient", 1); put("name", "") },
            "change_ingredient" to buildJsonObject { put("ingredient", 1) },
            "rename_recipe" to buildJsonObject {},
        )) {
            val result = run(draft, bad.first, bad.second)
            assertTrue(bad.first, result.isError)
            assertEquals(draft, result.proposal)
        }
        assertEquals(3, draft.ingredients.size)

        // Numbers sent as numeric strings still find the item.
        val byString = run(draft, "remove_ingredient", buildJsonObject { put("ingredient", JsonPrimitive("2")) })
        assertFalse(byString.isError)
    }

    @Test
    fun editsKeepUnicodeAndCompareWhatTheCookSees() {
        val original = recipeDraft()
        var draft = run(
            original,
            "change_ingredient",
            buildJsonObject {
                put("ingredient", 1)
                put("name", "beurre demi-sel 🧈")
                put("quantity", "½")
            },
        ).proposal
        draft = run(
            draft,
            "change_step",
            buildJsonObject {
                put("step", 1)
                put("ingredients", buildJsonArray { add(JsonPrimitive("½ beurre")); add(JsonPrimitive("½ beurre")) })
            },
        ).proposal
        assertEquals("beurre demi-sel 🧈", draft.ingredients[0].name)
        assertEquals(listOf("½ beurre", "½ beurre"), draft.steps[0].ingredients)

        assertFalse(draftChanged(original, original))
        // Removing butter and adding it back as new is no visible change.
        var replaced = run(original, "remove_ingredient", buildJsonObject { put("ingredient", 1) }).proposal
        replaced = run(
            replaced,
            "add_ingredient",
            buildJsonObject {
                put("name", "butter")
                put("quantity", "200")
                put("unit", "g")
                put("position", 1)
            },
        ).proposal
        assertFalse(draftChanged(original, replaced))
        replaced = run(replaced, "change_ingredient", buildJsonObject { put("ingredient", 1); put("unit", "grams") }).proposal
        assertTrue(draftChanged(original, replaced))

        val trimmed = recipeDraft(
            shortbread().copy(steps = listOf(SnapshotStep("Simmer.", listOf(" 2 tsp salt ", "  ")))),
        )!!
        assertEquals(listOf("2 tsp salt"), trimmed.steps[0].ingredients)
        val resent = run(
            trimmed,
            "change_step",
            buildJsonObject { put("step", 1); put("ingredients", buildJsonArray { add(JsonPrimitive("2 tsp salt")) }) },
        ).proposal
        assertFalse(draftChanged(trimmed, resent))
    }

    @Test
    fun anySequenceOfEditsKeepsEveryOriginRealAndDistinct() {
        runBlocking {
            val original = recipeDraft()
            val originalCopy = original.copy()
            checkAll(Arb.long(), Arb.list(Arb.int(0..9), 80..80)) { seed, moves ->
                val random = Random(seed)
                var draft = original
                for (move in moves) {
                    val arguments = randomArguments(random)
                    draft = run(draft, EDIT_TOOLS[move].name, arguments).proposal
                    for (origins in listOf(
                        draft.ingredients.mapNotNull { it.from },
                        draft.steps.mapNotNull { it.from },
                    )) {
                        assertEquals(
                            "after ${EDIT_TOOLS[move].name}: origins are distinct",
                            origins.size,
                            origins.distinct().size,
                        )
                        assertTrue(origins.all { it in 0 until 3 })
                    }
                    assertTrue(draft.title.trim().isNotEmpty())
                    assertTrue(draft.ingredients.all { it.name.trim().isNotEmpty() })
                    assertTrue(draft.steps.all { it.text.trim().isNotEmpty() })
                    assertTrue((draft.servings ?: 0) >= 1)
                }
                assertEquals(originalCopy, original)
            }
        }
    }

    private fun randomArguments(random: Random): JsonObject = buildJsonObject {
        val number = random.nextInt(-1, 9)
        put("ingredient", number)
        put("step", number)
        put("to", number)
        put("position", number)
        put(
            "name",
            listOf("", " ", "crème fraîche", "½ tsp salt", "<b>x</b>").random(random),
        )
        put(
            "text",
            listOf("", "Fold gently — don't overmix.", "Bake 🍪").random(random),
        )
        put("quantity", listOf("1", "", "½").random(random))
        put("unit", listOf("g", "").random(random))
        put("optional", random.nextBoolean())
        if (random.nextBoolean()) {
            put(
                "ingredients",
                buildJsonArray {
                    when (random.nextInt(3)) {
                        0 -> add(JsonPrimitive("1 egg"))
                        1 -> {
                            add(JsonPrimitive("1 egg"))
                            add(JsonPrimitive("1 egg"))
                        }
                        else -> add(JsonPrimitive(" "))
                    }
                },
            )
        }
        put("servings", listOf(0, 3, -1, 2.5).random(random))
        if (random.nextInt(3) == 0) {
            put("title", listOf("", "New").random(random))
        }
    }
}
