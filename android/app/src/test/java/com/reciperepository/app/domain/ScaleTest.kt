package com.reciperepository.app.domain

import io.kotest.property.Arb
import io.kotest.property.arbitrary.double
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScaleTest {

    @Test
    fun amountReadingAndRoundingMatchTheServer() {
        val cases = listOf(
            // Metric weights and volumes round to round figures.
            Triple("200", "g", 1.5) to "300",
            Triple("250", "g", 0.75) to "190",
            Triple("15", "ml", 0.5) to "7.5",
            Triple("200g flour", "", 0.25) to "50g flour",
            Triple("1.5 kg potatoes", "", 2.0 / 3.0) to "1 kg potatoes",
            // Everything else rounds to kitchen fractions.
            Triple("1 1/2", "cup", 2.0) to "3",
            Triple("1/2", "tsp", 0.5) to "¼",
            Triple("1½ tbsp olive oil", "", 1.0 / 3.0) to "½ tbsp olive oil",
            Triple("3", "", 0.5) to "1½",
            Triple("1", "", 1.0 / 3.0) to "⅓",
            Triple("2 eggs", "", 3.0) to "6 eggs",
            Triple("8", "", 1.5) to "12",
            Triple("1/8", "tsp", 0.25) to "⅛",
            // Ranges scale at both ends.
            Triple("2-3", "", 2.0) to "4-6",
            Triple("2 – 3 cloves garlic", "", 2.0) to "4 – 6 cloves garlic",
            Triple("1 to 2", "tbsp", 2.0) to "2 to 4",
            // Mixed numbers read in every common spelling.
            Triple("1-1/2 cups", "", 2.0) to "3 cups",
            Triple("1-1/2 cups", "", 0.5) to "¾ cups",
            Triple("3-1/2", "cup", 2.0) to "7",
            Triple("1-½ tsp", "", 2.0) to "3 tsp",
            Triple("1⁄2 cup", "", 2.0) to "1 cup",
            Triple("1 1⁄2 cups", "", 2.0) to "3 cups",
            Triple("1⅚ cups", "", 2.0) to "3⅔ cups",
            Triple("1  1/2 cups", "", 2.0) to "3 cups",
            Triple("1\u00a0½ cups", "", 2.0) to "3 cups",
            Triple("2 3-inch pieces ginger", "", 2.0) to "4 3-inch pieces ginger",
            // A second measure after a slash scales too.
            Triple("400g/14oz can tomatoes", "", 2.0) to "800g/28oz can tomatoes",
            Triple("200 g / 7 oz", "", 0.5) to "100 g / 3½ oz",
            Triple("2 tbsp/serving", "", 2.0) to "4 tbsp/serving",
            // Amounts that cannot be read whole are kept.
            Triple("1,5 kg", "", 2.0) to "1,5 kg",
            Triple("0,5", "l", 2.0) to "0,5",
            Triple("1,000 g", "", 2.0) to "1,000 g",
            Triple("1.5 1/2 cup", "", 2.0) to "1.5 1/2 cup",
            Triple("2 4/3 cups", "", 2.0) to "2 4/3 cups",
            Triple("1⅟ cup", "", 2.0) to "1⅟ cup",
            Triple("3-2 eggs", "", 2.0) to "3-2 eggs",
            Triple("2 - 1/2 cup", "", 2.0) to "2 - 1/2 cup",
            // Text without an amount is kept.
            Triple("to taste", "", 2.0) to "to taste",
            Triple("a pinch of salt", "", 2.0) to "a pinch of salt",
            Triple("", "g", 2.0) to "",
        )
        for ((input, expected) in cases) {
            assertEquals("${input.first} (${input.second})", expected, scaleText(input.first, input.second, input.third))
        }
    }

    @Test
    fun servingsChoicesFollowTheRecipeAndTheRequest() {
        val halved = Scale.of(4, 2)
        assertTrue(halved.isScaled())
        assertEquals(0.5, halved.factor, 1e-9)
        assertEquals(listOf(1L, 2L, 4L, 6L, 8L), halved.choices())
        val links = halved.links()
        assertEquals(ServesLink(2, active = true, asWritten = false), links.first { it.serves == 2L })
        assertEquals(ServesLink(4, active = false, asWritten = true), links.first { it.serves == 4L })

        val asWritten = Scale.of(8, null)
        assertFalse(asWritten.isScaled())
        assertEquals(listOf(2L, 4L, 8L, 12L, 16L), asWritten.choices())

        // No servings: nothing to scale from. Out of range: as written.
        assertNull(Scale.of(null, 3).serves)
        assertNull(Scale.of(null, 3).original)
        assertEquals(4L, Scale.of(4, 0).serves)
        assertEquals(4L, Scale.of(4, 1000).serves)
        assertNull(Scale.of(0, 3).serves)
        assertEquals("1", Scale.of(4, 4).quantity("1", "cup"))
    }

    @Test
    fun servingChoicesCenterTheDefaultBetweenTheModelsPicks() {
        val picks = listOf(4L, 8L, 16L, 24L, 32L)
        val scale = Scale.of(16, null, picks)
        assertEquals(picks, scale.choices())
        assertEquals(2, scale.choices().indexOf(16L))

        assertEquals(
            listOf(4L, 8L, 16L, 20L, 24L),
            servingChoices(16, listOf(1, 2, 4, 8, 16, 20, 24, 32, 48)),
        )
        assertEquals(listOf(8L, 16L, 24L), servingChoices(16, listOf(4, 8, 16, 24)))
        assertEquals(listOf(4L, 8L, 16L, 24L, 32L), servingChoices(16, listOf(4, 8)))
        assertEquals(listOf(1L, 2L, 3L), servingChoices(2, emptyList()))
        assertEquals(listOf(1L, 2L, 4L), servingChoices(1, emptyList()))
        assertEquals(listOf(2L, 3L, 6L, 9L, 12L), servingChoices(6, emptyList()))
        assertEquals(emptyList<Long>(), servingChoices(null, listOf(1, 2, 3)))
        assertEquals(emptyList<Long>(), servingChoices(0, listOf(1, 2, 3)))

        assertEquals(picks, parseServingChoices(encodeServingChoices(picks)))
        assertEquals(emptyList<Long>(), parseServingChoices(""))
        assertEquals(emptyList<Long>(), parseServingChoices("not json"))

        assertEquals(
            listOf(4L, 7L, 8L, 16L, 24L, 32L),
            Scale.of(16, 7, picks).choices(),
        )
    }

    @Test
    fun arbitraryTextNeverBreaksScalingAndOneIsIdentity() {
        runBlocking {
            checkAll(Arb.string(), Arb.double(0.0001, 10000.0)) { text, factor ->
                scaleText(text, "", factor)
                scaleText(text, "g", factor)
                scaleText(text, "cup", factor)
                assertEquals(text, scaleText(text, "", 1.0))
                assertEquals(text, scaleText(text, "g", 1.0))
            }
        }
        for (factor in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.0, -2.0)) {
            assertEquals("200 g flour", scaleText("200 g flour", "", factor))
        }
    }
}
