package com.reciperepository.app.search

import com.reciperepository.app.data.repo.Block
import com.reciperepository.app.domain.Section
import com.reciperepository.app.domain.charCount
import com.reciperepository.app.domain.splitWhitespace
import com.reciperepository.app.domain.trimUnicode
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalKotest::class)
class KeywordTest {

    /** The pure search pieces as src/tests/search.rs pins them down. */
    @Test
    fun keywordSearchMatchesTheServerGoldens() {
        assertEquals(
            listOf("tomato", "berri", "glass", "dish", "hummus", "couscous", "2", "egg"),
            tokens("Tomatoes, Berries and the Glass of Dishes; hummus/couscous 2 eggs"),
        )
        for ((one, many) in listOf(
            "cookie" to "cookies",
            "quiche" to "quiches",
            "brownie" to "brownies",
            "smoothie" to "smoothies",
            "berry" to "berries",
            "tomato" to "tomatoes",
            "dish" to "dishes",
            "glass" to "glasses",
            "box" to "boxes",
            "pie" to "pies",
        )) {
            assertEquals("$one / $many", tokens(one), tokens(many))
        }

        val sumac = listOf(
            Seed("salad", "Fattoush", "A bread salad.", listOf(step(0, "Finish with a pinch of sumac."))),
            Seed("rub", "Sumac rub"),
            Seed("dip", "Dip", "", listOf(ingredient(0, "sumac", "1", "tsp"))),
            Seed("cake", "Cake", "A sponge."),
        )
        assertEquals(listOf("rub", "dip", "salad"), rank("Sumac", sumac))
        assertTrue(rank("the and of", sumac).isEmpty())
        assertTrue(rank("saffron", sumac).isEmpty())
        assertTrue(rank("sumac", emptyList()).isEmpty())

        val chicken = listOf(
            Seed("both", "Chicken and rice"),
            Seed("chicken", "Roast chicken"),
            Seed("rice", "Rice pudding"),
            Seed("soup", "Soup", "Chicken stock."),
        )
        val ranked = rank("chicken rice", chicken)
        assertEquals("both", ranked.first())
        assertTrue(ranked.contains("rice"))

        val plurals = listOf(
            Seed("cookies", "Chocolate chip cookies"),
            Seed("brownies", "Fudgy brownies"),
        )
        assertEquals(listOf("cookies"), rank("cookie", plurals))
        assertEquals(listOf("brownies"), rank("brownie", plurals))

        val many = (0 until 40).map { Seed("r%02d".format(it), "Lentil soup") }
        assertEquals(MAX_RESULTS, rank("lentils", many).size)

        assertEquals("soup", normalizeQuery("  soup \n"))
        assertEquals("", normalizeQuery("   "))
        assertEquals(200, normalizeQuery("é".repeat(300)).charCount())

        assertEquals(
            "Times retained. pbs.org Next line",
            squash(
                "Times retained. ([pbs.org](https://www.pbs.org/food/stories/" +
                    "spanish-rice-recipe?utm_source=openai))\nNext line",
            ),
        )
        assertEquals("see now", squash("see https://example.com/thai-curry now"))
        assertEquals("plain words", squash("  plain   words "))
        val terms = keywordTerms("Tomato rice", "From https://example.com/spanish-rice", emptyList())
        assertFalse(terms.any { it == "spanish" })

        // The title counts three times, so a title word outweighs a passing mention.
        assertEquals(3, keywordTerms("Sumac rub", "", emptyList()).count { it == "sumac" })
    }

    /** Arbitrary Unicode, both sides, never throws and never leaves the library. */
    @Test
    fun keywordRankingHoldsItsInvariants(): Unit = runBlocking {
        checkAll(
            PropTestConfig(iterations = 100),
            Arb.string(0..80),
            Arb.list(Arb.string(0..80), 0..12),
        ) { query, texts ->
            val documents = texts.mapIndexed { index, text ->
                KeywordDocument("r$index", tokens(text))
            }
            val library = documents.mapTo(mutableSetOf()) { it.id }
            val ranked = keywordRank(query, documents)

            assertEquals(ranked, keywordRank(query, documents))
            assertTrue(ranked.size <= MAX_RESULTS)
            assertEquals(ranked.size, ranked.toSet().size)
            assertTrue(library.containsAll(ranked))
        }
    }

    /** The text transforms are total, keep their caps, and stay normalised. */
    @Test
    fun textTransformsHoldOnArbitraryUnicode(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 200), Arb.string(0..200)) { text ->
            val query = normalizeQuery(text)
            assertTrue(query.charCount() <= QUERY_LIMIT)
            assertEquals(query, normalizeQuery(query))
            assertEquals(query.trimUnicode(), query)

            val squashed = squash(text)
            assertEquals(squashed.trimUnicode(), squashed)
            assertEquals(squashed.splitWhitespace().joinToString(" "), squashed)
            assertTrue(squashed.splitWhitespace().size <= text.splitWhitespace().size)

            assertTrue(tokens(text).none { it.isEmpty() })
            keywordTerms(text, text, emptyList())
        }
    }

    private fun rank(query: String, seeds: List<Seed>): List<String> = keywordRank(
        query,
        seeds.map { KeywordDocument(it.id, keywordTerms(it.title, it.description, it.blocks)) },
    )

    private fun step(position: Long, text: String): Block =
        Block("step$position", Section.Step, position, text, "", "", false)

    private fun ingredient(position: Long, name: String, quantity: String, unit: String): Block =
        Block("ingredient$position", Section.Ingredient, position, name, quantity, unit, false)

    private data class Seed(
        val id: String,
        val title: String,
        val description: String = "",
        val blocks: List<Block> = emptyList(),
    )
}
