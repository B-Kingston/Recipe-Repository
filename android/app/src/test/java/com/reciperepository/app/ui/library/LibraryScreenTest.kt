package com.reciperepository.app.ui.library

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.search.LibrarySearch
import com.reciperepository.app.ui.theme.RecipeTheme
import java.time.Duration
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

/**
 * The library's whole journey through the real ViewModel, a real in-memory Room
 * library, and the stateless screen: file A–Z, switch shelf, search, open the
 * Thai folder, and show the empty library.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class LibraryScreenTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var images: ImageStore
    private lateinit var recipes: RecipeRepository
    private lateinit var settings: SettingsRepository
    private lateinit var viewModel: LibraryViewModel

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        images = testImages(context)
        recipes = RecipeRepository(db, images)
        settings = SettingsRepository(db)
        viewModel = LibraryViewModel(LibrarySearch(recipes, settings), images)
    }

    @After
    fun tearDown() {
        db.close()
        clearImages(context)
    }

    @Test
    fun libraryJourneyFilesSearchesAndOpensFolders() {
        val banana = add("Banana bread")
        add("Chickpea stew")
        val thai = add("Thai green curry")
        add("Zucchini fritters")
        runBlocking { recipes.setRecipePin(thai, "", "thai") }

        val opened = mutableListOf<String>()
        showLibrary(onOpenRecipe = { opened += it })

        awaitText("Banana bread")
        compose.onNodeWithText("B").assertIsDisplayed()
        compose.onNodeWithText("T").assertIsDisplayed()

        compose.onNodeWithText("Banana bread").performClick()
        assertEquals(listOf(banana), opened)

        compose.onNodeWithText("Cuisines").performClick()
        awaitText("Not sorted yet")
        compose.onNodeWithText("Thai").assertIsDisplayed()
        runBlocking { assertEquals("cuisines", settings.value("library_view")) }

        compose.onNodeWithText("A–Z").performClick()
        awaitText("Banana bread")

        compose.onNode(hasSetTextAction()).performTextInput("curry")
        awaitText("Results for “curry”")
        compose.onNodeWithText("Thai green curry").assertIsDisplayed()
        compose.onNodeWithText("Banana bread").assertDoesNotExist()

        compose.onNodeWithContentDescription("Clear search").performClick()
        awaitText("Banana bread")

        compose.onNode(hasSetTextAction()).performTextInput("thai food")
        awaitText("Open Thai")
        compose.onNodeWithText("Thai green curry").assertIsDisplayed()
        compose.onNodeWithText("Open Thai").performClick()
        awaitText("All cuisines")
        compose.onNodeWithText("Thai green curry").assertIsDisplayed()

        compose.onNodeWithText("All cuisines").performClick()
        awaitText("Not sorted yet")
        compose.onNodeWithText("Thai").assertIsDisplayed()
    }

    @Test
    fun emptyLibraryShowsNoRecipesYetAndAdds() {
        var added = false
        showLibrary(onAddRecipe = { added = true })

        awaitText("No recipes yet.")
        compose.onNodeWithText(
            "Describe a dish, mention a recipe you love, or paste a link to research.",
        ).assertIsDisplayed()
        compose.onNodeWithText("A–Z").assertDoesNotExist()

        compose.onAllNodesWithText("Add recipe").onFirst().performClick()
        assertTrue(added)
    }

    private fun showLibrary(
        onAddRecipe: () -> Unit = {},
        onOpenRecipe: (String) -> Unit = {},
    ) {
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                val state by viewModel.state.collectAsStateWithLifecycle()
                LibraryScreen(
                    state = state,
                    actions = LibraryActions(
                        addRecipe = onAddRecipe,
                        openRecipe = onOpenRecipe,
                        setQuery = viewModel::setQuery,
                        clearQuery = viewModel::clearQuery,
                        setShelf = viewModel::setShelf,
                        openFolder = viewModel::openFolder,
                        closeFolder = viewModel::closeFolder,
                        retry = viewModel::retry,
                    ),
                    photoFor = viewModel::photo,
                )
            }
        }
    }

    private fun add(title: String): String = runBlocking {
        recipes.createRecipe(generatedRecipe(title = title, plateName = ""))
    }

    /** Lets the Room emissions and the ViewModel's debounce run, then waits for [text]. */
    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }
}
