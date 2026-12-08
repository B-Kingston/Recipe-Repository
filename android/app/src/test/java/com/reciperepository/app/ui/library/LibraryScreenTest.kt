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
import com.reciperepository.app.data.db.ImportRunEntity
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.LibraryCard
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.media.importer.CAPTION_WAITING
import com.reciperepository.app.media.importer.ImportChannelState
import com.reciperepository.app.media.importer.ImportOptions
import com.reciperepository.app.media.importer.ImportStage
import com.reciperepository.app.media.importer.ImportStatus
import com.reciperepository.app.media.importer.OCR_WAITING
import com.reciperepository.app.media.importer.SPEECH_WAITING
import com.reciperepository.app.search.LibrarySearch
import com.reciperepository.app.ui.theme.RecipeTheme
import com.reciperepository.app.work.ActiveWork
import com.reciperepository.app.work.WORK_PREFS
import com.reciperepository.app.work.WorkAcknowledgements
import com.reciperepository.app.work.WorkDestination
import com.reciperepository.app.work.WorkNotifications
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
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
    private lateinit var activeWork: ActiveWork
    private lateinit var viewModel: LibraryViewModel

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        context.getSharedPreferences(WORK_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        db = testDatabase(context)
        images = testImages(context)
        recipes = RecipeRepository(db, images)
        settings = SettingsRepository(db)
        activeWork = ActiveWork(db, WorkAcknowledgements(context), WorkNotifications(context) { true })
        viewModel = LibraryViewModel(LibrarySearch(recipes, settings), images, activeWork)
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
        showLibrary(onOpenRecipe = { opened += it.id })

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

    @Test
    fun activeWorkShowsTheRunningStageOpensItAndDismissesAFinishedOne() {
        add("Banana bread")
        val running = addRun()
        val opened = mutableListOf<WorkDestination>()
        showLibrary(onOpenWork = { opened += it })

        awaitText("Importing the recipe")
        compose.onNodeWithText("Watching the video…").assertIsDisplayed()
        compose.onNodeWithText("Importing the recipe").performClick()
        assertEquals(listOf(WorkDestination.ImportRun(running)), opened)

        val finished = addRun(status = ImportStatus.Done, stage = ImportStage.Generate, createdAt = stamp(Instant.now().plusSeconds(1)))
        awaitText("Your recipe is ready")
        compose.onNodeWithText("Review").assertIsDisplayed()

        compose.onNodeWithContentDescription("Dismiss").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            compose.onAllNodesWithText("Your recipe is ready").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("Importing the recipe").assertIsDisplayed()

        // A retried run finishes with a new stamp; the result the cook dismissed must not hide it.
        updateRun(finished, stamp(Instant.now().plusSeconds(2)))
        awaitText("Your recipe is ready")
    }

    private fun showLibrary(
        onAddRecipe: () -> Unit = {},
        onOpenRecipe: (LibraryCard) -> Unit = {},
        onOpenWork: (WorkDestination) -> Unit = {},
    ) {
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                val state by viewModel.state.collectAsStateWithLifecycle()
                LibraryScreen(
                    state = state,
                    actions = viewModel.actions(
                        addRecipe = onAddRecipe,
                        openRecipe = onOpenRecipe,
                        openWork = onOpenWork,
                    ),
                    photoFor = viewModel::photo,
                )
            }
        }
    }

    private fun add(title: String): String = runBlocking {
        recipes.createRecipe(generatedRecipe(title = title, plateName = ""))
    }

    private fun addRun(
        status: ImportStatus = ImportStatus.Running,
        stage: ImportStage = ImportStage.Extract,
        createdAt: String = stamp(),
    ): String {
        val id = newId()
        runBlocking {
            db.importRunDao().insert(
                ImportRunEntity(
                    id = id,
                    sourceUrl = "https://www.instagram.com/reel/AbCdEf123/",
                    notes = "",
                    options = AppJson.encodeToString(ImportOptions()),
                    stage = stage.db,
                    status = status.db,
                    captionState = ImportChannelState.Waiting.db,
                    captionDetail = CAPTION_WAITING,
                    speechState = ImportChannelState.Waiting.db,
                    speechDetail = SPEECH_WAITING,
                    ocrState = ImportChannelState.Waiting.db,
                    ocrDetail = OCR_WAITING,
                    errorMessage = "",
                    errorSettings = false,
                    warnings = "[]",
                    details = "{}",
                    draftId = if (status == ImportStatus.Done) "draft-$id" else null,
                    createdAt = createdAt,
                    updatedAt = createdAt,
                ),
            )
        }
        return id
    }

    private fun updateRun(id: String, updatedAt: String) {
        runBlocking {
            val stored = requireNotNull(db.importRunDao().find(id))
            db.importRunDao().update(stored.copy(updatedAt = updatedAt))
        }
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
