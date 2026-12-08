package com.reciperepository.app.ui.add

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.ai.OPENAI_COMPATIBLE_SPEC
import com.reciperepository.app.ai.flow.AiBackends
import com.reciperepository.app.ai.flow.AiCalls
import com.reciperepository.app.ai.flow.GenerationJobs
import com.reciperepository.app.ai.flow.MediaCleaner
import com.reciperepository.app.ai.flow.RecipeGenerator
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.EndpointEntity
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.repo.DraftRepository
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.media.importer.VideoImporter
import com.reciperepository.app.ui.theme.RecipeTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Drives the real card, generation service and Room through the Add journey. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class AddRecipeScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private lateinit var drafts: DraftRepository
    private lateinit var settings: SettingsRepository
    private lateinit var secrets: SecretStore
    private lateinit var cleaner: MediaCleaner
    private lateinit var importer: VideoImporter
    private lateinit var jobs: GenerationJobs
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        clearImages(context)
        db = testDatabase(context)
        val images = ImageStore(context)
        val recipes = RecipeRepository(db, images)
        drafts = DraftRepository(db, images, recipes)
        settings = SettingsRepository(db)
        secrets = TestSecrets.create(context)
        server = MockWebServer().also { it.start() }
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
        val generator = RecipeGenerator(backends, calls, settings, drafts, images)
        cleaner = MediaCleaner(backends, calls, settings)
        jobs = GenerationJobs(db, { generator }, drafts) { jobId -> scheduledJob = jobId }
        importer = VideoImporter(
            db = db,
            cacheDir = context.cacheDir,
            lanes = unusedImportLanes(),
            cleaner = { cleaner },
            generator = { generator },
            drafts = drafts,
            schedule = { _ -> },
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
        db.close()
        clearImages(context)
    }

    private var scheduledJob: String? = null

    @Test
    fun aResearchPromptBecomesADraftAndOpensIt() {
        connect()
        server.enqueue(jsonResponse(completion(recipeReply())))
        var openedDraft: String? = null
        var ranInBackground = false
        val savedState = SavedStateHandle()
        val viewModel = AddRecipeViewModel(null, jobs, cleaner, importer, savedState)
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                AddRoute(
                    viewModel,
                    onBack = {},
                    onOpenDraft = { openedDraft = it },
                    onRunInBackground = { ranInBackground = true },
                )
            }
        }

        compose.onNodeWithContentDescription("What are we cooking?")
            .performTextInput("Shakshuka for four")
        compose.onNodeWithText("Research & generate").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Researching…").assertIsDisplayed()
        compose.onNodeWithText(
            "You can leave — it keeps going and lets you know when the recipe is ready.",
        ).assertIsDisplayed()
        compose.onNodeWithText("Run in background").performClick()
        assertTrue(ranInBackground)

        waitForUi { scheduledJob != null }
        // A card rebuilt from the same saved state finds the pending job again.
        val resumed = AddRecipeViewModel(null, jobs, cleaner, importer, savedState)
        assertEquals(AddWork.Researching, resumed.state.value.work)

        runBlocking { jobs.run(requireNotNull(scheduledJob)) }
        waitForUi { openedDraft != null }
        waitForUi { resumed.state.value.destination is AddDestination.Draft }

        val draft = runBlocking { drafts.findDraft(requireNotNull(openedDraft)) }
        assertEquals("Shakshuka", draft.recipe.title)
    }

    @Test
    fun aReelBecomesAChipAndWithoutACleanerShowsTheServersError() {
        var settingsOpened = false
        val viewModel = AddRecipeViewModel(null, jobs, cleaner, importer, SavedStateHandle())
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                AddRoute(viewModel, onBack = {}, onOpenSettings = { settingsOpened = true })
            }
        }
        val field = compose.onNodeWithContentDescription("What are we cooking?")

        field.performTextInput("https://www.instagram.com/reel/AbCdEf123/ a dal reel")
        compose.onNodeWithText("Reel · Instagram").assertIsDisplayed()
        compose.onNodeWithText("Import recipe").assertIsDisplayed()

        compose.onNodeWithText("Reel · Instagram").performClick()
        compose.onNodeWithText("Reel · Instagram").assertDoesNotExist()
        compose.onNodeWithText("Research & generate").assertIsDisplayed()

        field.performTextReplacement(
            "https://www.instagram.com/reel/Aaa/ https://www.instagram.com/reel/Bbb/",
        )
        compose.onNodeWithText("Import recipe").performClick()
        compose.onNodeWithText(
            "This card links 2 videos. A recipe is read from one video: remove the others.",
        ).assertIsDisplayed()

        field.performTextReplacement("https://www.instagram.com/reel/AbCdEf123/ a dal reel")
        compose.onNodeWithText("Import recipe").performClick()
        waitForUi { viewModel.state.value.error != null }
        compose.onNodeWithText(
            "The video cleaner's AI provider is not connected. Choose one in Settings before importing a video.",
        ).assertIsDisplayed()
        compose.onNodeWithText("Open Settings").performClick()

        assertTrue(settingsOpened)
        assertNull(scheduledJob)
    }

    private fun connect() {
        val id = newId()
        runBlocking {
            db.endpointDao().insert(
                EndpointEntity(
                    id = id,
                    name = "Mock AI",
                    spec = OPENAI_COMPATIBLE_SPEC,
                    baseUrl = server.url("/v1").toString().trimEnd('/'),
                    model = "mock-model",
                    createdAt = stamp(),
                    updatedAt = stamp(),
                    authFailedAt = null,
                ),
            )
            settings.setAiProvider(id)
            secrets.putApiKey(id, "sk-mock-key")
        }
    }

    private fun completion(content: String): String = buildJsonObject {
        put(
            "choices",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("finish_reason", "stop")
                        put("message", buildJsonObject { put("content", content) })
                    },
                )
            },
        )
    }.toString()

    private fun recipeReply(): String = buildJsonObject {
        put("recipe", AppJson.encodeToJsonElement(generatedRecipe()))
        put("sources", buildJsonArray {})
    }.toString()

    private fun jsonResponse(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    /** Robolectric keeps the main looper paused; idle it so the ViewModel's coroutines run. */
    private fun waitForUi(predicate: () -> Boolean) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            predicate()
        }
    }
}
