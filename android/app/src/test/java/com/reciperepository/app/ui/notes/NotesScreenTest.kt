package com.reciperepository.app.ui.notes

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.R
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.NoteRepository
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.ui.theme.RecipeTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Adds notes about the whole recipe and a version, edits one, then deletes one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class NotesScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var images: ImageStore
    private lateinit var recipes: RecipeRepository
    private lateinit var notes: NoteRepository
    private lateinit var recipeId: String

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        images = testImages(context)
        recipes = RecipeRepository(db, images)
        notes = NoteRepository(db, images)
        recipeId = runBlocking { recipes.createRecipe(generatedRecipe()) }
    }

    @After
    fun tearDown() {
        db.close()
        clearImages(context)
    }

    @Test
    fun notes_are_added_about_the_recipe_and_a_version_then_edited_and_deleted() {
        val viewModel = NotesViewModel(recipeId, notes, recipes, images, context.contentResolver)
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                NotesScreenHost(viewModel, onBack = {}, onChoosePhoto = {})
            }
        }
        waitForUi { viewModel.state.value is NotesUiState.Content }
        compose.waitForIdle()

        // No notes: the add form is open and adds about the whole recipe by default.
        compose.onNodeWithText("No notes yet.").assertIsDisplayed()
        compose.onNodeWithTag(TAG_NOTE_BODY)
            .performScrollTo()
            .performTextInput("Too salty with a whole stock cube. Use half next time.")
        compose.onNodeWithText("Add note").performScrollTo().performClick()
        waitForUi { content(viewModel).notes.size == 1 }

        compose.onNodeWithText("Add note").performScrollTo().performClick()
        compose.onNodeWithTag(TAG_NOTE_BODY).performScrollTo().performTextInput("Less salt, more acid.")
        compose.onNodeWithTag(TAG_NOTE_ABOUT).performScrollTo().performClick()
        val versionLabel = context.getString(R.string.notes_about_current, 1L, "Recipe created with AI")
        compose.onNodeWithText(versionLabel).performClick()
        compose.onNodeWithText("Add note").performScrollTo().performClick()
        waitForUi { content(viewModel).notes.size == 2 }
        assertEquals(1L, content(viewModel).notes.first().version)
        compose.onNodeWithText(
            context.getString(R.string.notes_about_sentence, 1L, "Recipe created with AI"),
            substring = true,
        ).assertIsDisplayed()

        compose.onAllNodesWithText("Edit")[0].performScrollTo().performClick()
        compose.onNodeWithTag(TAG_NOTE_BODY).performScrollTo().performTextReplacement("Halve the salt.")
        compose.onNodeWithText("Save note").performScrollTo().performClick()
        waitForUi { content(viewModel).notes.first().body == "Halve the salt." }

        compose.onAllNodesWithText("Delete")[0].performScrollTo().performClick()
        compose.onNodeWithText("Delete this note?").assertIsDisplayed()
        compose.onNodeWithText("Delete note").performClick()
        waitForUi { content(viewModel).notes.size == 1 }

        val remaining = content(viewModel).notes.single()
        assertEquals("Too salty with a whole stock cube. Use half next time.", remaining.body)
        assertNull(remaining.version)
        runBlocking {
            val stored = notes.notes(recipeId).single()
            assertEquals(remaining.body, stored.body)
            assertNull(stored.version)
        }
    }

    private fun content(viewModel: NotesViewModel): NotesUiState.Content =
        viewModel.state.value as NotesUiState.Content

    /** Robolectric keeps the main looper paused; idle it so the ViewModel's Room and flow work runs. */
    private fun waitForUi(predicate: () -> Boolean) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            predicate()
        }
    }
}
