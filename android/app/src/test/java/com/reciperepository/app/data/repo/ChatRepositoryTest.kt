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
import com.reciperepository.app.domain.Source
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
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
            sourcesJson = AppJson.encodeToString(
                listOf(Source("Recipe", "https://example.com/recipe")),
            ),
            proposal = AnswerProposal.Ready("Made vegan", ChatProposal(before, after), base),
        )

        val finished = chats.thread(recipeId).last()
        assertEquals(ChatStatus.Done, finished.status)
        assertEquals(ChangeState.Ready, finished.changeState)
        assertEquals(listOf("Recipe"), finished.sources.map { it.title })
        assertTrue(finished.proposal != null)

        val divider = { label: String, _: RecipeSnapshot, _: RecipeSnapshot ->
            label.ifEmpty { "Changed" }
        }
        assertTrue(chats.acceptProposal(recipeId, answer, divider))
        val saved = recipes.recipe(recipeId)
        assertEquals(listOf("firm tofu", "salt"), saved.ingredients.map { it.text })
        assertEquals(eggsBlock, saved.ingredients.first().id)
        assertEquals(4, saved.steps.size)
        assertEquals("Serve with bread.", saved.steps.last().text)
        assertEquals("", saved.chartJson)
        assertEquals(listOf("Chat: Made vegan", "Recipe created with AI"), recipes.versions(recipeId).map { it.label })
        val dividerRow = chats.thread(recipeId).last()
        assertEquals(ChatRole.Change, dividerRow.role)
        assertEquals("Made vegan", dividerRow.content)
        assertEquals(ChangeState.Applied, chats.thread(recipeId)[1].changeState)
        assertFalse(chats.acceptProposal(recipeId, answer, divider))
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
            sourcesJson = "",
            proposal = AnswerProposal.Ready(
                "Serves 8",
                ChatProposal(secondBefore, detailsOnly),
                secondBase,
            ),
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
        val stale = runCatching {
            chats.acceptProposal(recipeId, secondAnswer, divider)
        }.exceptionOrNull()
        assertTrue(stale is DataError.Stale)
        assertEquals("Renamed", recipes.recipe(recipeId).title)
        assertEquals(ChangeState.Ready, chats.thread(recipeId).single { it.id == secondAnswer }.changeState)
        assertTrue(chats.declineProposal(recipeId, secondAnswer))
        assertFalse(chats.acceptProposal(recipeId, secondAnswer, divider))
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
}
