package com.reciperepository.app.ui.draft

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.ai.OPENAI_COMPATIBLE_SPEC
import com.reciperepository.app.ai.flow.AiBackends
import com.reciperepository.app.ai.flow.AiCalls
import com.reciperepository.app.ai.flow.GenerationJobs
import com.reciperepository.app.ai.flow.RecipeGenerator
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.EndpointEntity
import com.reciperepository.app.data.fakeJpeg
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.repo.DataError
import com.reciperepository.app.data.repo.DraftRepository
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.repo.ThumbCandidate
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.GeneratedRecipe
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.media.evidence.MediaEvidence
import com.reciperepository.app.media.evidence.OcrSnippet
import com.reciperepository.app.media.evidence.TranscriptSegment
import com.reciperepository.app.ui.theme.RecipeTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The draft review's journeys through the real ViewModel, Room, and generation jobs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class DraftScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var images: ImageStore
    private lateinit var recipes: RecipeRepository
    private lateinit var drafts: DraftRepository
    private lateinit var settings: SettingsRepository
    private lateinit var secrets: SecretStore
    private lateinit var server: MockWebServer
    private lateinit var jobs: GenerationJobs

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        images = testImages(context)
        recipes = RecipeRepository(db, images)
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
        val generator = RecipeGenerator(
            backends,
            AiCalls(db.endpointDao(), db.loginHealthDao()),
            settings,
            drafts,
            images,
        )
        // Alterations run inline so the test follows the job without WorkManager.
        jobs = GenerationJobs(db, generator, drafts) { jobId -> jobs.run(jobId) }
    }

    @After
    fun tearDown() {
        server.shutdown()
        db.close()
        clearImages(context)
    }

    @Test
    fun draft_review_saves_the_chosen_frame_and_consumes_the_draft() {
        val evidence = MediaEvidence.assemble(
            sourceUrl = "https://www.instagram.com/reel/abc",
            title = "Shakshuka reel",
            description = "eggs in tomato",
            durationSeconds = 40,
            transcriptSegments = listOf(TranscriptSegment(0.0, 2.0, "Simmer the tomatoes")),
            ocr = listOf(OcrSnippet(1, "6 eggs")),
            warnings = listOf("The caption was shorter than the audio."),
        ).copy(cleanedRecipeText = "Dish: Shakshuka. Simmer the tomatoes until thick.")
        val draftId = runBlocking {
            val id = drafts.createDraft(
                generatedRecipe(),
                listOf(Source("Shakshuka reel", evidence.sourceUrl)),
                AppJson.encodeToString(evidence),
            )
            drafts.storeThumbnails(id, listOf(ThumbCandidate(3, fakeJpeg(1)), ThumbCandidate(9, fakeJpeg(2))))
            id
        }
        val frames = runBlocking { drafts.thumbnails(draftId) }
        val viewModel = DraftViewModel(draftId, drafts, images, jobs)
        var savedId: String? = null
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                DraftRoute(viewModel = viewModel, onBack = {}, onSaved = { savedId = it })
            }
        }
        waitForState(viewModel) { it is DraftUiState.Ready }
        assertNull((viewModel.state.value as DraftUiState.Ready).selectedCandidate)

        compose.onNodeWithText("Draft for review · not saved yet").assertIsDisplayed()
        compose.onNodeWithText("Shakshuka").assertIsDisplayed()
        compose.onNodeWithText("Eggs poached in a spiced tomato sauce.").assertIsDisplayed()
        compose.onNodeWithText("tomatoes").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("800 g").performScrollTo().assertIsDisplayed()

        compose.onNodeWithText("~9s").performScrollTo().assertIsDisplayed().performClick()
        waitForState(viewModel) { (it as? DraftUiState.Ready)?.selectedCandidate == 1 }

        compose.onNodeWithText("From the video · 1 note").performScrollTo().performClick()
        compose.onNodeWithText("Recipe-only evidence sent to the final model")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Dish: Shakshuka. Simmer the tomatoes until thick.")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("• The caption was shorter than the audio.")
            .performScrollTo().assertIsDisplayed()

        compose.onNodeWithText("Save recipe").performScrollTo().performClick()
        waitForState(viewModel) { savedId != null }

        val saved = runBlocking { recipes.recipe(requireNotNull(savedId)) }
        assertEquals(frames[1].imagePath, saved.thumbnailPath)
        assertEquals("Shakshuka", saved.title)
        assertTrue(
            runBlocking { runCatching { drafts.findDraft(draftId) }.exceptionOrNull() } is DataError.NotFound,
        )
    }

    @Test
    fun discarding_asks_first_and_removes_the_draft() {
        val draftId = createDraft()
        val viewModel = DraftViewModel(draftId, drafts, images, jobs)
        var backed = false
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                DraftRoute(viewModel = viewModel, onBack = { backed = true })
            }
        }
        waitForState(viewModel) { it is DraftUiState.Ready }

        compose.onNodeWithText("Discard").performScrollTo().performClick()
        compose.onNodeWithText("Discard this draft?").assertIsDisplayed()
        compose.onNodeWithText("You will need to research it again to get it back.").assertIsDisplayed()
        compose.onNodeWithText("Keep draft").performClick()
        compose.onNodeWithText("Discard this draft?").assertDoesNotExist()
        assertEquals("Shakshuka", runBlocking { drafts.findDraft(draftId) }.recipe.title)

        compose.onNodeWithText("Discard").performScrollTo().performClick()
        compose.onNodeWithText("Discard draft").performClick()
        waitForState(viewModel) { backed }
        assertTrue(
            runBlocking { runCatching { drafts.findDraft(draftId) }.exceptionOrNull() } is DataError.NotFound,
        )
    }

    @Test
    fun a_missing_draft_shows_the_expired_page_and_the_way_back() {
        val viewModel = DraftViewModel("missing-draft", drafts, images, jobs)
        var added = false
        var backed = false
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                DraftRoute(
                    viewModel = viewModel,
                    onBack = { backed = true },
                    onAddRecipe = { added = true },
                )
            }
        }
        waitForState(viewModel) { it == DraftUiState.Expired }

        compose.onNodeWithText("This draft is no longer available").assertIsDisplayed()
        compose.onNodeWithText(
            "Drafts are kept for 24 hours. This one has expired, or it was already saved to your library.",
        ).assertIsDisplayed()

        compose.onNodeWithText("Research a new recipe").performClick()
        assertTrue(added)
        compose.onNodeWithText("Back to library").performClick()
        assertTrue(backed)
    }

    @Test
    fun altering_validates_the_request_then_opens_a_new_draft() {
        useMockEndpoint()
        val draftId = createDraft()
        server.enqueue(jsonResponse(completion(recipeReply(generatedRecipe(title = "Green shakshuka")))))
        val viewModel = DraftViewModel(draftId, drafts, images, jobs)
        var alteredId: String? = null
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                DraftRoute(viewModel = viewModel, onBack = {}, onAltered = { alteredId = it })
            }
        }
        waitForState(viewModel) { it is DraftUiState.Ready }

        compose.onNodeWithText("Create altered draft").performScrollTo().performClick()
        waitForState(viewModel) {
            (it as? DraftUiState.Ready)?.alterError?.message == "Comments is required."
        }
        compose.onNodeWithText("Comments is required.").performScrollTo().assertIsDisplayed()

        viewModel.updateInstruction("a".repeat(4_001))
        compose.onNodeWithText("Create altered draft").performScrollTo().performClick()
        waitForState(viewModel) {
            (it as? DraftUiState.Ready)?.alterError?.message == "Keep the request under 4000 characters."
        }
        compose.onNodeWithText("Keep the request under 4000 characters.").performScrollTo().assertIsDisplayed()

        compose.onNodeWithTag(TAG_DRAFT_INSTRUCTION)
            .performScrollTo()
            .performTextReplacement("Make it green")
        compose.onNodeWithText("Create altered draft").performScrollTo().performClick()
        waitForState(viewModel) { alteredId != null }

        val newDraftId = requireNotNull(alteredId)
        assertNotEquals(draftId, newDraftId)
        assertEquals("Green shakshuka", runBlocking { drafts.findDraft(newDraftId) }.recipe.title)
        assertEquals("Shakshuka", runBlocking { drafts.findDraft(draftId) }.recipe.title)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun an_alteration_that_needs_settings_offers_settings() {
        runBlocking { settings.setAiProvider("missing") }
        val draftId = createDraft()
        val viewModel = DraftViewModel(draftId, drafts, images, jobs)
        var openedSettings = false
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                DraftRoute(
                    viewModel = viewModel,
                    onBack = {},
                    onOpenSettings = { openedSettings = true },
                )
            }
        }
        waitForState(viewModel) { it is DraftUiState.Ready }

        viewModel.updateInstruction("Make it green")
        compose.onNodeWithText("Create altered draft").performScrollTo().performClick()
        waitForState(viewModel) { (it as? DraftUiState.Ready)?.alterError?.needsSettings == true }
        compose.onNodeWithText(AppError.AiNotConfigured().userMessage)
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Open Settings").performScrollTo().performClick()
        assertTrue(openedSettings)
        assertEquals("Shakshuka", runBlocking { drafts.findDraft(draftId) }.recipe.title)
    }

    private fun createDraft(): String = runBlocking {
        drafts.createDraft(generatedRecipe(), listOf(Source("Reel", "https://www.instagram.com/reel/abc")))
    }

    private fun useMockEndpoint() = runBlocking {
        val endpointId = newId()
        db.endpointDao().insert(
            EndpointEntity(
                id = endpointId,
                name = "Mock AI",
                spec = OPENAI_COMPATIBLE_SPEC,
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                model = "mock-model",
                createdAt = stamp(),
                updatedAt = stamp(),
                authFailedAt = null,
            ),
        )
        settings.setAiProvider(endpointId)
        secrets.putApiKey(endpointId, "sk-mock-key")
    }

    private fun waitForState(viewModel: DraftViewModel, predicate: (DraftUiState) -> Boolean) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            predicate(viewModel.state.value)
        }
        compose.waitForIdle()
    }

    private fun recipeReply(recipe: GeneratedRecipe): String = buildJsonObject {
        put("recipe", AppJson.encodeToJsonElement(recipe))
        put("sources", buildJsonArray {})
    }.toString()

    /** A Chat Completions reply whose assistant message is [content]. */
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

    private fun jsonResponse(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)
}
