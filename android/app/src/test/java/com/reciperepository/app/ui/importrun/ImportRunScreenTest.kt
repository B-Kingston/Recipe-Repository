package com.reciperepository.app.ui.importrun

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.ai.flow.AiBackends
import com.reciperepository.app.ai.flow.AiCalls
import com.reciperepository.app.ai.flow.MediaCleaner
import com.reciperepository.app.ai.flow.RecipeGenerator
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.repo.DraftRepository
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.media.importer.CAPTION_WAITING
import com.reciperepository.app.media.importer.ImportCapture
import com.reciperepository.app.media.importer.ImportChannel
import com.reciperepository.app.media.importer.ImportChannelState
import com.reciperepository.app.media.importer.ImportDetails
import com.reciperepository.app.media.importer.ImportOptions
import com.reciperepository.app.media.importer.ImportRunStore
import com.reciperepository.app.media.importer.ImportStage
import com.reciperepository.app.media.importer.ImportStatus
import com.reciperepository.app.media.importer.NOT_READ_DETAIL
import com.reciperepository.app.media.importer.OCR_WAITING
import com.reciperepository.app.media.importer.SPEECH_WAITING
import com.reciperepository.app.media.importer.VideoImporter
import com.reciperepository.app.ui.add.unusedImportLanes
import com.reciperepository.app.ui.theme.RecipeTheme
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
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

/** Drives one stored import from cleaning through failure, retry, and a ready draft. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ImportRunScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private lateinit var importer: VideoImporter
    private lateinit var store: ImportRunStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        val images = ImageStore(context)
        val recipes = RecipeRepository(db, images)
        val drafts = DraftRepository(db, images, recipes)
        val settings = SettingsRepository(db)
        val secrets: SecretStore = TestSecrets.create(context)
        val http = OkHttpClient()
        val backends = AiBackends(
            http,
            settings,
            db.endpointDao(),
            secrets,
            CodexAuth(http, secrets),
            ClaudeAuth(http, secrets),
        )
        val calls = AiCalls(db.endpointDao(), db.loginHealthDao())
        val cleaner = MediaCleaner(backends, calls, settings)
        val generator = RecipeGenerator(backends, calls, settings, drafts, images)
        importer = VideoImporter(
            db = db,
            cacheDir = context.cacheDir,
            lanes = unusedImportLanes(),
            cleaner = { cleaner },
            generator = { generator },
            drafts = drafts,
            schedule = { _ -> },
        )
        store = ImportRunStore(db)
    }

    @After
    fun tearDown() {
        db.close()
        clearImages(context)
    }

    @Test
    fun theRunShowsItsStagesAndMovesFromStoppedToReady() {
        val runId = runBlocking {
            val id = importer.start(URL, "", ImportOptions())
            val run = requireNotNull(store.find(id))
            store.update(
                run.copy(
                    stage = ImportStage.Clean,
                    caption = ImportChannel(ImportChannelState.Found, "42 words"),
                    speech = ImportChannel(ImportChannelState.Waiting, SPEECH_WAITING),
                    onScreenText = ImportChannel(ImportChannelState.Waiting, OCR_WAITING),
                    details = ImportDetails(title = "Dal", description = "red lentils", durationSeconds = 42),
                ),
            )
            id
        }
        var reviewed: String? = null
        var settingsOpened = false
        var ranInBackground = false
        val viewModel = ImportRunViewModel(runId, importer)
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                ImportRunRoute(
                    viewModel = viewModel,
                    onBack = {},
                    onReviewDraft = { reviewed = it },
                    onOpenSettings = { settingsOpened = true },
                    onRunInBackground = { ranInBackground = true },
                )
            }
        }
        waitForUi { viewModel.state.value is ImportRunUiState.Content }

        compose.onNodeWithText("Importing the recipe").assertIsDisplayed()
        compose.onNodeWithText(URL).assertIsDisplayed()
        compose.onNodeWithText("Picking out the recipe…").assertIsDisplayed()
        compose.onNodeWithText("Watch the video").assertIsDisplayed()
        compose.onNodeWithText("Pick out the recipe").assertIsDisplayed()
        compose.onNodeWithText("Write the draft").assertIsDisplayed()
        compose.onNodeWithText("What the video gave").assertIsDisplayed()
        compose.onNodeWithText("Caption").assertIsDisplayed()
        compose.onNodeWithText("42 words").assertIsDisplayed()
        compose.onNodeWithText("Listening…").assertIsDisplayed()
        compose.onNodeWithText("Reading frames…").assertIsDisplayed()
        compose.onNodeWithText(
            "You can leave — it keeps going and lets you know when the recipe is ready.",
        ).assertIsDisplayed()
        compose.onNodeWithText("Run in background").performClick()
        assertTrue(ranInBackground)

        runBlocking {
            val run = requireNotNull(store.find(runId))
            store.update(
                run.copy(
                    status = ImportStatus.Failed,
                    errorMessage = AppError.AiNotConfigured().userMessage,
                    needsSettings = true,
                    caption = ImportChannel(ImportChannelState.None, NOT_READ_DETAIL),
                    speech = ImportChannel(ImportChannelState.None, NOT_READ_DETAIL),
                    onScreenText = ImportChannel(ImportChannelState.None, NOT_READ_DETAIL),
                ),
            )
        }
        waitForUi { (viewModel.state.value as? ImportRunUiState.Content)?.run?.status == ImportStatus.Failed }

        compose.onNodeWithText("Import stopped").assertIsDisplayed()
        compose.onNodeWithText("Import stopped.").assertIsDisplayed()
        compose.onNodeWithText(AppError.AiNotConfigured().userMessage).assertIsDisplayed()
        compose.onNodeWithText("Try again").assertIsDisplayed()
        compose.onNodeWithText("Run in background").assertDoesNotExist()
        compose.onNodeWithText("Open Settings").performClick()
        assertTrue(settingsOpened)

        compose.onNodeWithText("Try again").performClick()
        waitForUi { (viewModel.state.value as? ImportRunUiState.Content)?.run?.status == ImportStatus.Running }
        compose.onNodeWithText("Importing the recipe").assertIsDisplayed()
        compose.onNodeWithText("Watching the video…").assertIsDisplayed()
        compose.onNodeWithText(CAPTION_WAITING).assertIsDisplayed()

        runBlocking {
            val run = requireNotNull(store.find(runId))
            store.update(
                run.copy(
                    stage = ImportStage.Generate,
                    status = ImportStatus.Done,
                    draftId = "draft-1",
                    caption = ImportChannel(ImportChannelState.Found, "4 words"),
                    speech = ImportChannel(ImportChannelState.Found, "6 words"),
                    onScreenText = ImportChannel(ImportChannelState.Found, "1 card"),
                    details = ImportDetails(
                        title = "Dal",
                        description = "red lentils",
                        durationSeconds = 42,
                        transcript = "Warm the ghee",
                        captures = listOf(ImportCapture(1, "1 cup red lentils", "1 cup red lentils")),
                        cleanedRecipeText = "Dish: Dal",
                    ),
                ),
            )
        }
        waitForUi { (viewModel.state.value as? ImportRunUiState.Content)?.run?.status == ImportStatus.Done }

        compose.onNodeWithText("Your recipe is ready").assertIsDisplayed()
        compose.onNodeWithText("Done.").assertIsDisplayed()
        compose.onNodeWithText("Review recipe").assertIsDisplayed()
        compose.onNodeWithText("Ready for your review.").assertIsDisplayed()

        compose.onNodeWithText("Technical details").performScrollTo().performClick()
        compose.onNodeWithText("Warm the ghee").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Dish: Dal").performScrollTo().assertIsDisplayed()

        compose.onNodeWithText("Review recipe").performScrollTo().performClick()
        assertEquals("draft-1", reviewed)
    }

    /** Robolectric keeps the main looper paused; idle it so the ViewModel's Room flow runs. */
    private fun waitForUi(predicate: () -> Boolean) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            predicate()
        }
    }

    private companion object {
        const val URL = "https://www.instagram.com/reel/AbCdEf123/"
    }
}
