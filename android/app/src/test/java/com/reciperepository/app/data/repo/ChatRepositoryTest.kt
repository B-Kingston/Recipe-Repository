package com.reciperepository.app.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.ChatRole
import com.reciperepository.app.data.db.ChatStatus
import com.reciperepository.app.data.db.ChangeState
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.ChatProposal
import com.reciperepository.app.domain.ProposedIngredient
import com.reciperepository.app.domain.ProposedStep
import com.reciperepository.app.domain.RecipeProposal
import com.reciperepository.app.domain.RecipeSnapshot
import com.reciperepository.app.domain.SnapshotIngredient
import com.reciperepository.app.domain.SnapshotStep
import com.reciperepository.app.domain.Source
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalKotest::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatRepositoryTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var images: ImageStore
    private lateinit var recipes: RecipeRepository
    private lateinit var chats: ChatRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        images = testImages(context)
        recipes = RecipeRepository(db, images)
        chats = ChatRepository(db, recipes)
    }

    @After
    fun tearDown() {
        db.close()
        clearImages(context)
    }

    @Test
    fun a_chat_proposal_applies_in_place_or_refuses_once_the_recipe_moved(): Unit = runBlocking {
        val recipeId = recipes.createRecipe(generatedRecipe())
        assertEquals(1L, chats.currentVersion(recipeId))
        val before = recipes.recipeSnapshot(recipeId)
        val base = recipes.recipe(recipeId).updatedAt
        val eggsBlock = recipes.recipe(recipeId).ingredients.first().id

        val answer = requireNotNull(chats.startTurn(recipeId, "  Make it vegan  "))
        assertNull(chats.startTurn(recipeId, "Second question"))
        val thread = chats.thread(recipeId)
        assertEquals(listOf(ChatRole.User, ChatRole.Assistant), thread.map { it.role })
        assertEquals("Make it vegan", thread[0].content)
        assertEquals(ChatStatus.Pending, thread[1].status)

        val after = RecipeProposal(
            title = before.title,
            description = before.description,
            servings = 6,
            prepMinutes = before.prepMinutes,
            cookMinutes = before.cookMinutes,
            ingredients = listOf(
                ProposedIngredient(from = 0, name = "firm tofu", quantity = "400", unit = "g"),
                ProposedIngredient(from = null, name = "salt", quantity = "1", unit = "tsp"),
            ),
            steps = listOf(
                ProposedStep(from = 0, text = before.steps[0].text, ingredients = before.steps[0].ingredients),
                ProposedStep(
                    from = 1,
                    text = "Simmer the tomatoes with salt.",
                    ingredients = listOf("800 g tomatoes", "1 tsp salt"),
                ),
                ProposedStep(
                    from = 2,
                    text = "Crumble in the tofu and cover.",
                    ingredients = listOf("400 g firm tofu"),
                ),
                ProposedStep(from = null, text = "Serve with bread."),
            ),
        )
        chats.finishAnswer(
            recipeId,
            answer,
            "Swapped the eggs for tofu.",
            sources = listOf(
                Source("Recipe", "https://example.com/recipe"),
                Source("Bad", "javascript:alert(1)"),
                Source("Duplicate", "https://example.com/recipe"),
            ),
            proposal = AnswerProposal.Ready("Made vegan", ChatProposal(before, after), base),
        )

        val finished = chats.thread(recipeId).last()
        assertEquals(ChatStatus.Done, finished.status)
        assertEquals(ChangeState.Ready, finished.changeState)
        assertEquals(listOf("Recipe"), finished.sources.map { it.title })
        assertTrue(finished.proposal != null)

        assertTrue(chats.acceptProposal(recipeId, answer))
        val saved = recipes.recipe(recipeId)
        assertEquals(listOf("firm tofu", "salt"), saved.ingredients.map { it.text })
        assertEquals(eggsBlock, saved.ingredients.first().id)
        assertEquals(4, saved.steps.size)
        assertEquals("Serve with bread.", saved.steps.last().text)
        assertEquals("", saved.chartJson)
        assertEquals(listOf("Chat: Made vegan", "Recipe created with AI"), recipes.versions(recipeId).map { it.label })
        val divider = chats.thread(recipeId).last()
        assertEquals(ChatRole.Change, divider.role)
        assertEquals("Made vegan", divider.content)
        assertEquals(ChangeState.Applied, chats.thread(recipeId)[1].changeState)
        assertFalse(chats.acceptProposal(recipeId, answer))
        assertTrue(db.searchDao().search("tofu").any { it.recipeId == recipeId })
        assertTrue(db.searchDao().search("crack").isEmpty())

        val secondBase = recipes.recipe(recipeId).updatedAt
        val secondBefore = recipes.recipeSnapshot(recipeId)
        val secondAnswer = requireNotNull(chats.startTurn(recipeId, "Serve 8"))
        val detailsOnly = RecipeProposal(
            title = secondBefore.title,
            description = secondBefore.description,
            servings = 8,
            prepMinutes = secondBefore.prepMinutes,
            cookMinutes = secondBefore.cookMinutes,
            ingredients = secondBefore.ingredients.mapIndexed { index, item ->
                ProposedIngredient(index, item.name, item.quantity, item.unit, item.optional)
            },
            steps = secondBefore.steps.mapIndexed { index, step ->
                ProposedStep(index, step.text, step.ingredients)
            },
        )
        chats.finishAnswer(
            recipeId,
            secondAnswer,
            "Serves 8 now.",
            emptyList(),
            AnswerProposal.Ready("Serves 8", ChatProposal(secondBefore, detailsOnly), secondBase),
        )
        assertTrue(
            recipes.updateRecipe(
                recipeId,
                RecipeDetails(
                    title = "Renamed",
                    description = saved.description,
                    servings = saved.servings,
                    prepMinutes = saved.prepMinutes,
                    cookMinutes = saved.cookMinutes,
                    plateName = saved.plateName,
                ),
            ),
        )
        val stale = runCatching { chats.acceptProposal(recipeId, secondAnswer) }.exceptionOrNull()
        assertTrue(stale is DataError.Stale)
        assertEquals("Renamed", recipes.recipe(recipeId).title)
        assertEquals(ChangeState.Ready, chats.thread(recipeId).single { it.id == secondAnswer }.changeState)
        assertTrue(chats.declineProposal(recipeId, secondAnswer))
        assertFalse(chats.acceptProposal(recipeId, secondAnswer))
        assertEquals(
            ChangeState.Discarded,
            chats.thread(recipeId).single { it.id == secondAnswer }.changeState,
        )

        val interrupted = requireNotNull(chats.startTurn(recipeId, "Still there?"))
        chats.failInterrupted()
        val failed = chats.thread(recipeId).single { it.id == interrupted }
        assertEquals(ChatStatus.Failed, failed.status)
        assertEquals("The answer was interrupted. Ask again.", failed.content)
        chats.clear(recipeId)
        assertTrue(chats.thread(recipeId).isEmpty())
    }

    @Test
    fun chat_text_helpers_tidy_labels_and_store_only_web_sources(): Unit = runBlocking {
        assertEquals("Made vegan", modelLabel("  made   vegan. "))
        assertEquals("", modelLabel("a one two three four"))
        assertEquals("", modelLabel("Scaled the whole recipe up for a crowd"))
        assertEquals("", modelLabel("   "))

        val before = snapshot()
        val servings = before.copy(servings = 6)
        val title = before.copy(title = "Other")
        val ingredients = before.copy(
            ingredients = before.ingredients + SnapshotIngredient("salt", "1", "tsp", false),
        )
        val method = before.copy(steps = before.steps + SnapshotStep("Serve.", emptyList()))
        assertEquals("Recipe saved", changeSummary(before, before))
        assertEquals("Servings changed", changeSummary(before, servings))
        assertEquals("Title changed", changeSummary(before, title))
        assertEquals("Ingredients changed", changeSummary(before, ingredients))
        assertEquals("Title and servings changed", changeSummary(before, title.copy(servings = 6)))
        assertEquals("Recipe changed", changeSummary(before, before.copy(title = "A", servings = 6, steps = method.steps)))
        assertEquals("Servings changed", dividerLabel("", before, servings))

        val json = sourcesJson(
            listOf(
                Source("", " https://example.com/one "),
                Source("Two", "https://example.com/two"),
                Source("Duplicate", "https://example.com/two"),
                Source("Local", "file:///etc/passwd"),
            ) + (1..20).map { Source("Page $it", "https://example.com/$it") },
        )
        val kept = AppJson.decodeFromString<List<Source>>(json)
        assertEquals(8, kept.size)
        assertEquals("https://example.com/one", kept[0].title)
        assertEquals("https://example.com/one", kept[0].url)
        assertEquals(8, kept.map { it.url }.toSet().size)

        checkAll(PropTestConfig(iterations = 100), Arb.list(Arb.string(), 0..20)) { values ->
            val stored = sourcesJson(values.map { Source("title", it) })
            if (stored.isNotEmpty()) {
                val decoded = AppJson.decodeFromString<List<Source>>(stored)
                assertTrue(decoded.size <= 8)
                assertTrue(decoded.all { it.url.startsWith("https://") || it.url.startsWith("http://") })
                assertEquals(decoded.size, decoded.map { it.url }.toSet().size)
                assertTrue(decoded.all { it.title.isNotEmpty() })
            }
        }

        val proposal = afterProposal(snapshot())
        assertTrue(proposal.changes(snapshot()))
        val chat = ChatProposal(snapshot(), proposal)
        assertEquals("Flatbread", chat.after.title)
    }

    private fun snapshot(servings: Long = 4): RecipeSnapshot = RecipeSnapshot(
        schemaVersion = 1,
        title = "Shakshuka",
        plateName = "",
        description = "Eggs in sauce",
        servings = servings,
        prepMinutes = 10,
        cookMinutes = 25,
        ingredients = listOf(SnapshotIngredient("eggs", "6", "", false)),
        steps = listOf(SnapshotStep("Crack in the eggs.", listOf("6 eggs"))),
    )

    private fun afterProposal(before: RecipeSnapshot): RecipeProposal = RecipeProposal(
        title = "Flatbread",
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
}
