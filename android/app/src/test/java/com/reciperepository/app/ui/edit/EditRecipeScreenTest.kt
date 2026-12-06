package com.reciperepository.app.ui.edit

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.ui.theme.RecipeTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Drives the real ViewModel and repository through the screen's main editing journey. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class EditRecipeScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var recipes: RecipeRepository
    private lateinit var recipeId: String

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        recipes = RecipeRepository(db, testImages(context))
        recipeId = runBlocking { recipes.createRecipe(generatedRecipe()) }
    }

    @After
    fun tearDown() {
        db.close()
        clearImages(context)
    }

    @Test
    fun editing_details_and_blocks_records_versions_and_drops_the_chart() {
        val viewModel = EditRecipeViewModel(recipeId, recipes)
        var left = false
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                EditScreenHost(viewModel) { left = true }
            }
        }
        waitForUi { viewModel.state.value is EditUiState.Content }
        compose.waitForIdle()

        compose.onNodeWithTag(TAG_TITLE).performScrollTo().performTextReplacement("Green shakshuka")

        compose.onNodeWithText("Add ingredient").performScrollTo().performClick()
        compose.onNodeWithTag(TAG_BLOCK_TEXT).performScrollTo().performTextInput("salt")
        compose.onNodeWithTag(TAG_BLOCK_QUANTITY).performTextInput("1")
        compose.onNodeWithTag(TAG_BLOCK_UNIT).performTextInput("tsp")
        compose.onNodeWithText("Add ingredient").performScrollTo().performClick()
        waitForUi { content(viewModel).ingredients.any { it.text == "salt" } }

        compose.onNodeWithContentDescription("More actions for step 2")
            .performScrollTo()
            .performClick()
        compose.onNodeWithText("Move step up").performClick()
        waitForUi {
            content(viewModel).steps.firstOrNull()?.text == "Simmer the tomatoes until thick."
        }

        compose.onNodeWithContentDescription("More actions for eggs")
            .performScrollTo()
            .performClick()
        compose.onNodeWithText("Delete ingredient").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Delete this ingredient?").assertIsDisplayed()
        compose.onNodeWithText("Delete ingredient").performClick()
        waitForUi { content(viewModel).ingredients.none { it.text == "eggs" } }

        compose.onNodeWithText("Save details").performScrollTo().performClick()
        waitForUi { left }

        runBlocking {
            val recipe = recipes.recipe(recipeId)
            assertEquals("Green shakshuka", recipe.title)
            assertEquals("", recipe.chartJson)
            assertTrue(recipe.ingredients.none { it.text == "eggs" })
            assertTrue(recipe.ingredients.any { it.text == "salt" && it.quantity == "1" && it.unit == "tsp" })
            assertEquals(
                listOf(
                    "Simmer the tomatoes until thick.",
                    "Sizzle the olive oil in a wide pan.",
                    "Crack in the eggs, cover, and poach.",
                ),
                recipe.steps.map { it.text },
            )
            val labels = recipes.versions(recipeId).map { it.label }
            assertEquals("Details edited", labels.first())
            assertTrue(
                labels.containsAll(
                    listOf("Details edited", "Ingredient added", "Step reordered", "Ingredient deleted"),
                ),
            )
        }
    }

    private fun content(viewModel: EditRecipeViewModel): EditUiState.Content =
        viewModel.state.value as EditUiState.Content

    /** Robolectric keeps the main looper paused; idle it so the ViewModel's Room and flow work runs. */
    private fun waitForUi(predicate: () -> Boolean) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            predicate()
        }
    }
}
