package com.reciperepository.app.ui.versions

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.NoteRepository
import com.reciperepository.app.data.repo.RecipeDetails
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.ui.theme.RecipeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Version history and restore through the real ViewModel and an in-memory Room database. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class VersionsScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var images: ImageStore
    private lateinit var recipes: RecipeRepository
    private lateinit var notes: NoteRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        images = testImages(context)
        recipes = RecipeRepository(db, images)
        notes = NoteRepository(db, images)
    }

    @After
    fun tearDown() {
        db.close()
        clearImages(context)
        Dispatchers.resetMain()
    }

    @Test
    fun history_restores_an_old_version_and_protects_the_newest() {
        val id = runBlocking {
            val id = recipes.createRecipe(generatedRecipe())
            recipes.updateRecipe(
                id,
                RecipeDetails(
                    title = "Green shakshuka",
                    description = "Spicy.",
                    servings = 6,
                    prepMinutes = 15,
                    cookMinutes = 30,
                    plateName = "Shakshuka",
                ),
            )
            id
        }
        val viewModel = VersionsViewModel(recipes, notes, id)
        var backed = false
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                VersionsRoute(viewModel = viewModel, onBack = { backed = true })
            }
        }
        compose.waitForContent(viewModel)

        compose.onNodeWithText("Current").assertIsDisplayed()
        compose.onNodeWithText("v2 · Details edited").assertIsDisplayed()
        compose.onNodeWithText("v1 · Recipe created with AI").assertIsDisplayed()
        compose.onNodeWithText("Green shakshuka").assertIsDisplayed()

        compose.onNodeWithText("v2 · Details edited").performClick()
        compose.waitUntil(10_000) {
            (viewModel.state.value as? VersionsUiState.Content)?.shown?.version == 2L
        }
        compose.onNodeWithText("Delete version").assertDoesNotExist()

        compose.onNodeWithText("v1 · Recipe created with AI").performClick()
        compose.waitUntil(10_000) {
            (viewModel.state.value as? VersionsUiState.Content)?.shown?.version == 1L
        }
        compose.onNodeWithText("Shakshuka").assertIsDisplayed()
        compose.onNodeWithText("Delete version").assertIsDisplayed()

        compose.onNodeWithText("Make this the current recipe").performScrollTo().performClick()
        compose.onNodeWithText("Replace the current recipe?").assertIsDisplayed()
        compose.onAllNodesWithText("Make this the current recipe")
            .filterToOne(hasAnyAncestor(isDialog()))
            .performClick()

        compose.waitUntil(10_000) { backed }
        assertEquals("Shakshuka", runBlocking { recipes.recipe(id) }.title)
        assertEquals("Restored version 1", runBlocking { recipes.versions(id).first().label })
    }

    private fun ComposeContentTestRule.waitForContent(viewModel: VersionsViewModel) {
        waitUntil(10_000) { viewModel.state.value is VersionsUiState.Content }
        waitForIdle()
    }
}
