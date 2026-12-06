package com.reciperepository.app.domain

import io.kotest.property.Arb
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProposalDiffTest {

    private fun snapshot(): RecipeSnapshot = RecipeSnapshot(
        title = "Shakshuka",
        plateName = "",
        description = "Eggs in sauce",
        servings = 4,
        prepMinutes = 10,
        cookMinutes = 25,
        ingredients = listOf(SnapshotIngredient("eggs", "6", "", optional = false)),
        steps = listOf(SnapshotStep("Crack in the eggs.", listOf("6 eggs"))),
    )

    private fun proposalOver(before: RecipeSnapshot): RecipeProposal = RecipeProposal(
        title = before.title,
        description = before.description,
        servings = before.servings,
        prepMinutes = before.prepMinutes,
        cookMinutes = before.cookMinutes,
        ingredients = before.ingredients.mapIndexed { index, item ->
            ProposedIngredient(index, item.name, item.quantity, item.unit, item.optional)
        },
        steps = before.steps.mapIndexed { index, step ->
            ProposedStep(index, step.text, step.ingredients)
        },
    )

    @Test
    fun labelsSummariesAndSourcesMatchTheServer() {
        assertEquals("Made vegan", modelLabel(" made vegan. "))
        assertEquals("Serves 6", modelLabel("Serves 6"))
        assertEquals("Eggs → tofu", modelLabel("Eggs → tofu"))
        assertEquals("", modelLabel("Swapped the eggs for tofu"))
        assertEquals("", modelLabel("Extraordinarilylongsingleword"))
        assertEquals("", modelLabel("   "))

        val before = snapshot()
        var after = snapshot()
        assertEquals("Recipe saved", changeSummary(before, after))
        after = after.copy(servings = 6)
        assertEquals("Servings changed", changeSummary(before, after))
        after = after.copy(ingredients = listOf(SnapshotIngredient("eggs", "9", "", false)))
        assertEquals("Servings and ingredients changed", changeSummary(before, after))
        after = after.copy(steps = listOf(SnapshotStep("Crack in 9 eggs.", emptyList())))
        assertEquals("Recipe changed", changeSummary(before, after))
        assertEquals("Serves 6", dividerLabel("Serves 6", before, after))
        assertEquals("Recipe changed", dividerLabel("", before, after))

        assertEquals("", sourcesJson(emptyList()))
        val kept: List<Source> = AppJson.decodeFromString(
            sourcesJson(
                listOf(
                    Source("Serious Eats", "https://www.seriouseats.com/shakshuka"),
                    Source("Again", "https://www.seriouseats.com/shakshuka"),
                    Source("Script", "javascript:alert(1)"),
                    Source("", "http://example.com/a"),
                    Source("Data", "data:text/html,hi"),
                ),
            ),
        )
        assertEquals(
            listOf(
                Source("Serious Eats", "https://www.seriouseats.com/shakshuka"),
                Source("http://example.com/a", "http://example.com/a"),
            ),
            kept,
        )
        val many: List<Source> = AppJson.decodeFromString(
            sourcesJson((0 until 12).map { Source("p", "https://example.com/$it") }),
        )
        assertEquals(MAX_SOURCES, many.size)

        assertEquals("abc", clip("abc", 3))
        assertEquals("abcd…", clip("abcdef", 5))
        assertEquals("🥚…", clip("🥚🥚🥚", 2))
    }

    @Test
    fun proposalsMustChangeSomethingAndNameRealDistinctItems() {
        val before = snapshot()
        val same = proposalOver(before)
        assertFalse(validProposal(before, same))
        val ok = same.copy(servings = 8)
        assertTrue(validProposal(before, ok))
        assertFalse(validProposal(before, ok.copy(ingredients = ok.ingredients.map { it.copy(from = 5) })))
        assertFalse(validProposal(before, ok.copy(ingredients = ok.ingredients.map { it.copy(from = -1) })))
        assertFalse(validProposal(before, ok.copy(steps = ok.steps.map { it.copy(from = -1) })))
        assertFalse(
            validProposal(before, ok.copy(ingredients = ok.ingredients + ok.ingredients[0])),
        )
        assertFalse(validProposal(before, ok.copy(steps = ok.steps.map { it.copy(text = "  ") })))
        assertFalse(validProposal(before, ok.copy(title = "")))
        assertFalse(validProposal(before, ok.copy(ingredients = ok.ingredients.map { it.copy(name = "x".repeat(5000)) })))

        // The limits count characters, not bytes.
        val longStep = ok.copy(steps = ok.steps.map { it.copy(text = "é".repeat(4000)) })
        assertTrue(validProposal(before, longStep))
        assertFalse(validProposal(before, longStep.copy(steps = longStep.steps.map { it.copy(text = it.text + "é") })))
        assertFalse(
            validProposal(before, ok.copy(steps = ok.steps.map { it.copy(ingredients = listOf("x".repeat(4001))) })),
        )
        val extras = (0 until 200).map { ProposedIngredient(null, "item $it") }
        assertFalse(validProposal(before, ok.copy(ingredients = ok.ingredients + extras)))
        for (servings in listOf(-1L, 100_001L)) {
            assertFalse(validProposal(before, ok.copy(servings = servings)))
        }
        assertFalse(validProposal(before, ok.copy(cookMinutes = -5)))
        assertFalse(validProposal(before, ok.copy(description = "d".repeat(4001))))
    }

    @Test
    fun diffsMarkOnlyTheChangedWords() {
        assertEquals(
            listOf(
                Segment(DiffKind.Same, "Bake at"),
                Segment(DiffKind.Delete, "180C"),
                Segment(DiffKind.Insert, "160C"),
                Segment(DiffKind.Same, "for"),
                Segment(DiffKind.Delete, "25"),
                Segment(DiffKind.Insert, "30"),
                Segment(DiffKind.Same, "minutes."),
            ),
            wordDiff("Bake at 180C for 25 minutes.", "Bake at 160C for 30 minutes."),
        )
        assertEquals(listOf(Segment(DiffKind.Insert, "Serve.")), wordDiff("", "Serve."))
        assertEquals(listOf(Segment(DiffKind.Same, "same words")), wordDiff("same words", "same words"))
        assertEquals(
            listOf(
                Segment(DiffKind.Same, "Add"),
                Segment(DiffKind.Delete, "½"),
                Segment(DiffKind.Insert, "1"),
                Segment(DiffKind.Same, "tsp crème fraîche 🥚"),
            ),
            wordDiff("Add ½ tsp crème fraîche 🥚", "Add 1 tsp crème fraîche 🥚"),
        )

        val long = (0 until 401).joinToString(" ") { "w$it" }
        val runs = wordDiff(long, "short")
        assertEquals(2, runs.size)
        assertEquals(DiffKind.Delete, runs[0].kind)
        assertEquals(DiffKind.Insert, runs[1].kind)
        assertEquals(401, runs[0].text.split(' ').size)
    }

    @Test
    fun theViewShowsMovesAndPutsRemovedItemsWhereTheyWere() {
        var before = snapshot()
        before = before.copy(
            steps = listOf("One.", "Two.", "Three.").map { SnapshotStep(it, emptyList()) },
        )
        val after = proposalOver(before).let {
            it.copy(steps = listOf(it.steps[2], it.steps[0]))
        }
        val view = proposalView(ChatProposal(before, after), stale = false)
        assertEquals(
            listOf(Triple("moved", "Step 1", "was step 3"), Triple("removed", "Was step 2", "")),
            view.steps.map { Triple(it.kind.wire, it.place, it.movedFrom) },
        )
        assertEquals("2 steps", view.summary)
        assertTrue(view.details.isEmpty() && view.ingredients.isEmpty())
        assertFalse(view.stale)

        val detailed = proposalView(
            ChatProposal(before, proposalOver(before).copy(servings = 6, description = "")),
            stale = true,
        )
        assertEquals(listOf("Description", "Servings"), detailed.details.map { it.name })
        assertEquals(listOf("Eggs in sauce", "4"), detailed.details.map { it.before })
        assertEquals(listOf("none", "6"), detailed.details.map { it.after })
        assertEquals("2 details", detailed.summary)
        assertTrue(detailed.stale)

        // A repeated line dropped from a step reads as a deletion.
        val repeated = before.copy(
            steps = listOf(SnapshotStep("Scramble.", listOf("6 eggs", "6 eggs"))),
        )
        val dropped = proposalOver(repeated).let {
            it.copy(steps = it.steps.map { step -> step.copy(ingredients = listOf("6 eggs")) })
        }
        val uses = proposalView(ChatProposal(repeated, dropped), stale = false).steps.single().uses
        assertTrue(uses.any { it.kind == DiffKind.Delete })

        // A negative or out-of-range origin from model output is shown as an addition,
        // never indexed.
        val malformed = proposalOver(before).let {
            it.copy(ingredients = listOf(ProposedIngredient(-1, "salt")))
        }
        val malformedView = proposalView(ChatProposal(before, malformed), stale = false)
        assertEquals(1, malformedView.ingredients.count { it.kind == ItemKind.Added })
    }

    @Test
    fun aDiffReconstructsBothSides() {
        runBlocking {
            checkAll(Arb.list(Arb.string(), 0..20), Arb.list(Arb.string(), 0..20)) { old, new ->
                val tokens = diffTokens(old, new)
                assertEquals(old, tokens.filter { it.kind != DiffKind.Insert }.map { it.text })
                assertEquals(new, tokens.filter { it.kind != DiffKind.Delete }.map { it.text })
            }
        }
        val old = (0 until 401).map { "old$it" }
        val new = (0 until 401).map { "new$it" }
        val tokens = diffTokens(old, new)
        assertEquals(old, tokens.filter { it.kind == DiffKind.Delete }.map { it.text })
        assertEquals(new, tokens.filter { it.kind == DiffKind.Insert }.map { it.text })
    }
}
