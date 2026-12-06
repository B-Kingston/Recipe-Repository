package com.reciperepository.app.domain

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartTest {

    private val bread = BlockLine(id = "i", text = "bread", quantity = "1", unit = "slice", optional = false)

    private fun chartJson(vararg steps: ChartStep): String = AppJson.encodeToString(
        ChartRecipe(version = 1, steps = steps.toList()),
    )

    @Test
    fun inferredIngredientsAndStepSelectionMatchTheServer() {
        assertEquals(
            listOf("2 tbsp olive oil"),
            inferStepIngredients(
                "Heat 2 tbsp olive oil until shimmering.",
                listOf(
                    BlockLine("a", "olive oil", "2", "tbsp", false),
                    BlockLine("b", "salt", "1", "tsp", false),
                ),
            ),
        )
        assertNull(selectedChartStep(null, 5))
        assertEquals(0, selectedChartStep(0, 5))
        assertEquals(2, selectedChartStep(3, 5))
        assertEquals(4, selectedChartStep(999, 5))
        assertNull(selectedChartStep(1, 0))
    }

    @Test
    fun aMatchingStoredChartLaysOutItsAdditions() {
        val json = chartJson(
            ChartStep("heat", 0, listOf(IngredientUse(0, "1 slice")), emptyList()),
            ChartStep("toast", 180, emptyList(), listOf(0)),
        )
        val chart = buildChart(
            title = "Toast",
            chartJson = json,
            ingredients = listOf(bread),
            steps = listOf(ChartStepInput("Heat pan"), ChartStepInput("Toast bread")),
            requested = 2,
            scale = Scale.none(),
        )
        assertEquals(2, chart.cells.size)
        assertEquals(2, chart.stepCount)
        assertFalse(chart.cells[0].active)
        assertTrue(chart.cells[1].active)
        assertEquals("toast", chart.cells[1].label)
        assertEquals(listOf("1 slice bread"), chart.leaves.map { it.label })
        assertTrue(chart.leaves.single().active)
        assertTrue(chart.unlinked.isEmpty())
        assertEquals(2, chart.detail?.step)
        assertEquals("Toast bread", chart.detail?.text)
        assertEquals(180L, chart.detail?.timerSeconds)
        assertTrue(chart.detail?.hasPrevious == true)
        assertFalse(chart.detail?.hasNext == true)
    }

    @Test
    fun aMissingOrStaleChartFallsBackToTheStepList() {
        val salt = BlockLine("s", "salt", "1", "tsp", false)
        val steps = listOf(
            ChartStepInput("Heat pan over medium high heat"),
            ChartStepInput("Toast bread", listOf("1 slice bread")),
        )
        val fallback = buildChart(
            title = "Toast",
            chartJson = "",
            ingredients = listOf(bread, salt),
            steps = steps,
            requested = 1,
            scale = Scale.of(2, 1),
        )
        assertEquals(listOf("Heat pan over medium high", "Toast bread"), fallback.cells.map { it.label })
        assertEquals(listOf("Preparation", "1 slice bread"), fallback.leaves.map { it.label })
        assertEquals(listOf(true, false), fallback.leaves.map { it.active })
        assertEquals(listOf(false, true), fallback.leaves.map { it.dimmed })
        assertEquals(listOf("½ tsp salt"), fallback.unlinked)
        assertEquals(1, fallback.detail?.step)

        // A stored chart that no longer matches the steps is ignored.
        val stale = chartJson(ChartStep("only", 0, emptyList(), emptyList()))
        assertEquals(2, buildChart("Toast", stale, listOf(bread, salt), steps, null, Scale.none()).stepCount)
        // A chart whose ingredient uses are invalid is ignored too.
        val invalid = chartJson(
            ChartStep("one", 0, listOf(IngredientUse(7, "1")), emptyList()),
            ChartStep("two", 0, emptyList(), emptyList()),
        )
        assertEquals("Heat pan over medium high", buildChart("Toast", invalid, listOf(bread, salt), steps, null, Scale.none()).cells[0].label)
    }

    @Test
    fun stepsBeyondTheFlowAreNeverSelected() {
        runBlocking {
            checkAll(Arb.int(-1000, 1000), Arb.int(0, 50)) { requested, count ->
                val selected = selectedChartStep(requested, count)
                if (count == 0) {
                    assertNull(selected)
                } else {
                    assertTrue(selected != null && selected in 0 until count)
                }
            }
        }
    }

    @Test
    fun arbitraryStoredJsonAndStepTextsNeverBreakTheChart() {
        runBlocking {
            checkAll(Arb.string(), Arb.list(Arb.string(), 0..4)) { json, texts ->
                val chart = buildChart(
                    title = "T",
                    chartJson = json,
                    ingredients = listOf(bread),
                    steps = texts.map { ChartStepInput(it) },
                    requested = 1,
                    scale = Scale.of(2, 1),
                )
                assertEquals(texts.size, chart.stepCount)
                assertTrue(chart.cells.all { it.span >= 1 })
                assertTrue(chart.leaves.all { it.row in chart.leaves.indices })
            }
        }
    }
}
