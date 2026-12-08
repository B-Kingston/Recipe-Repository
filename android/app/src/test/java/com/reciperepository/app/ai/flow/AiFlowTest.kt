package com.reciperepository.app.ai.flow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.CODEX_PI_PROVIDER
import com.reciperepository.app.ai.OPENAI_COMPATIBLE_SPEC
import com.reciperepository.app.ai.array
import com.reciperepository.app.ai.obj
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.ClaudeCredential
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.ai.oauth.CodexCredential
import com.reciperepository.app.ai.provider.Completion
import com.reciperepository.app.ai.provider.CompletionRequest
import com.reciperepository.app.ai.provider.ModelCatalog
import com.reciperepository.app.ai.provider.ModelClient
import com.reciperepository.app.ai.provider.ModelMessage
import com.reciperepository.app.ai.search.WebSearch
import com.reciperepository.app.ai.string
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.ChangeState
import com.reciperepository.app.data.db.ChatStatus
import com.reciperepository.app.data.db.EndpointEntity
import com.reciperepository.app.data.repo.ChatMessage
import com.reciperepository.app.data.repo.ChatRepository
import com.reciperepository.app.data.repo.DraftRepository
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.NoteRepository
import com.reciperepository.app.data.repo.RecipeDetails
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.repo.ThumbCandidate
import com.reciperepository.app.data.fakeJpeg
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.ChartRecipe
import com.reciperepository.app.domain.GeneratedRecipe
import com.reciperepository.app.domain.ReasoningEffort
import com.reciperepository.app.domain.SearchMode
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.retryGuidance
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.media.evidence.MediaEvidence
import com.reciperepository.app.media.evidence.OcrSnippet
import com.reciperepository.app.media.evidence.TranscriptSegment
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiFlowTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var server: MockWebServer
    private lateinit var secrets: SecretStore
    private lateinit var settings: SettingsRepository
    private lateinit var endpointId: String
    private lateinit var recipes: RecipeRepository
    private lateinit var drafts: DraftRepository
    private lateinit var chats: ChatRepository
    private lateinit var notes: NoteRepository
    private lateinit var generator: RecipeGenerator
    private lateinit var jobs: GenerationJobs
    private lateinit var chat: RecipeChat
    private lateinit var cleaner: MediaCleaner
    private lateinit var logins: AiLogins
    private lateinit var models: ModelDiscovery
    private var clock = 1_000_000L

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        val images = ImageStore(context)
        recipes = RecipeRepository(db, images)
        drafts = DraftRepository(db, images, recipes)
        chats = ChatRepository(db, recipes)
        notes = NoteRepository(db, images)
        settings = SettingsRepository(db)
        secrets = TestSecrets.create(context)
        server = MockWebServer().also { it.start() }
        endpointId = newId()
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
        val http = OkHttpClient()
        val backends = AiBackends(http, settings, db.endpointDao(), secrets, CodexAuth(http, secrets), ClaudeAuth(http, secrets))
        val calls = AiCalls(db.endpointDao(), db.loginHealthDao())
        generator = RecipeGenerator(backends, calls, settings, drafts, images)
        jobs = GenerationJobs(db, { generator }, drafts) { _ -> }
        chat = RecipeChat(
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
            backends,
            calls,
            settings,
            secrets,
            WebSearch(http, mapOf("tavily" to server.url("/tavily").toString().trimEnd('/'))),
            chats,
            recipes,
            notes,
        )
        cleaner = MediaCleaner(backends, calls, settings)
        logins = AiLogins(ModelCatalog(http), db.endpointDao(), db.loginHealthDao(), secrets, CodexAuth(http, secrets), ClaudeAuth(http, secrets))
        models = ModelDiscovery(ModelCatalog(http), db.endpointDao(), secrets, now = { clock })
    }

    @After
    fun tearDown() {
        server.shutdown()
        db.close()
        clearImages(context)
    }

    @Test
    fun aVideoEvidenceGenerationSavesTheDraftAndAnAlterationMakesANewOne(): Unit = runBlocking {
        server.enqueue(jsonResponse(completion(recipeReply())))
        val draftId = generator.generate("", evidence = evidence(), notes = "Extra context from the cook")

        val draft = drafts.findDraft(draftId)
        assertEquals("Shakshuka", draft.recipe.title)
        assertEquals(listOf(Source("Dal reel", "https://www.instagram.com/reel/abc")), draft.sources)
        assertTrue(draft.evidenceJson.contains("\"source_url\""))
        drafts.storeThumbnails(draftId, listOf(ThumbCandidate(3, fakeJpeg(7))))

        val body = bodyOf(server)
        assertEquals("mock-model", body.string("model"))
        val messages = messages(body)
        assertTrue(messages.first().string("content").orEmpty().contains("imported social-video evidence"))
        assertTrue(messages.first().string("content").orEmpty().contains("Recipe JSON schema"))
        val prompt = messages.last().string("content").orEmpty()
        assertTrue(prompt.contains("Original social URL (attribution only):\nhttps://www.instagram.com/reel/abc"))
        assertTrue(prompt.contains("CLEANED RECIPE-ONLY VIDEO EVIDENCE:\nDish: Dal"))
        assertTrue(prompt.contains("USER'S ADDITIONAL CONTEXT:\nExtra context from the cook"))

        // An alteration makes a new draft from the same evidence and leaves the original.
        server.enqueue(jsonResponse(completion(recipeReply(generatedRecipe(title = "Green shakshuka")))))
        val alterJobId = jobs.alter(draftId, "  Make it green  ")
        jobs.run(alterJobId)
        val alterJob = requireNotNull(db.aiJobDao().find(alterJobId))
        assertEquals(AiJobStatus.Done.db, alterJob.status)
        assertEquals(draftId, alterJob.sourceDraftId)
        val alteredId = requireNotNull(alterJob.draftId)
        assertTrue(alteredId != draftId)
        val altered = drafts.findDraft(alteredId)
        assertEquals("Green shakshuka", altered.recipe.title)
        assertEquals(draft.sources, altered.sources)
        assertEquals(draft.evidenceJson, altered.evidenceJson)
        val copiedThumbnails = drafts.thumbnails(alteredId)
        assertEquals(listOf(3L), copiedThumbnails.map { it.seconds })
        assertEquals(fakeJpeg(7).toList(), ImageStore(context).read(copiedThumbnails.single().imagePath)?.toList())
        val alterRequest = bodyOf(server)
        assertTrue(messages(alterRequest).first().string("content").orEmpty().contains("imported social-video evidence"))
        assertEquals(
            "User requested changes:\nMake it green\n\nCurrent recipe JSON:\n" + AppJson.encodeToString(draft.recipe),
            messages(alterRequest).last().string("content"),
        )
        assertThrows(AppError.BadRequest::class.java) { runBlocking { jobs.alter(draftId, "   ") } }
        assertThrows(AppError.NotFound::class.java) { runBlocking { jobs.alter("missing", "Make it green") } }

        val recipeId = drafts.applyDraft(draftId)
        val saved = recipes.recipe(recipeId)
        val chart = AppJson.decodeFromString<ChartRecipe>(saved.chartJson)
        assertEquals(listOf("Heat the oil", "Simmer sauce", "Poach eggs"), chart.steps.map { it.chart_label })
        // The original's application does not consume the altered draft.
        assertEquals("Green shakshuka", drafts.findDraft(alteredId).recipe.title)

        // The Add room's video links belong to the import, not a research generation.
        val video = assertThrows(AppError.BadRequest::class.java) {
            runBlocking { generator.generate("https://www.instagram.com/reel/abc") }
        }
        assertTrue(video.userMessage.contains("social video"))
        val many = assertThrows(AppError.BadRequest::class.java) {
            runBlocking {
                generator.generate(
                    "https://www.instagram.com/reel/one and https://www.instagram.com/reel/two",
                )
            }
        }
        assertEquals("This card links 2 videos. A recipe is read from one video: remove the others.", many.userMessage)
        assertThrows(AppError.BadRequest::class.java) { runBlocking { jobs.start("   ") } }
    }

    @Test
    fun aRefusedReplyIsRetriedOnceWithTheRetryGuidance(): Unit = runBlocking {
        val incomplete = generatedRecipe().copy(steps = generatedRecipe().steps.take(1))
        server.enqueue(jsonResponse(completion(recipeReply(incomplete))))
        server.enqueue(jsonResponse(completion(recipeReply())))

        val draftId = generator.generate("Shakshuka for four")
        assertEquals("Shakshuka", drafts.findDraft(draftId).recipe.title)
        val first = messages(bodyOf(server)).last().string("content").orEmpty()
        val second = messages(bodyOf(server)).last().string("content").orEmpty()
        assertEquals("Shakshuka for four", first)
        assertEquals("Shakshuka for four" + retryGuidance(evidence = false, searchMode = SearchMode.Off), second)
    }

    @Test
    fun aRefusedKeyFlagsTheEndpointUntilASuccessClearsItAndIsNeverRetried(): Unit = runBlocking {
        server.enqueue(jsonResponse("""{"error":{"message":"bad key"}}""", status = 401))
        val refused = assertThrows(AppError.AiLoginRefused::class.java) {
            runBlocking { generator.generate("Soup") }
        }
        assertEquals(
            "Mock AI rejected its API key. Remove it in Settings and add it again with a working key, then try again.",
            refused.userMessage,
        )
        assertNotNull(db.endpointDao().find(endpointId)?.authFailedAt)
        assertEquals(1, server.requestCount)

        server.enqueue(jsonResponse(completion(recipeReply())))
        generator.generate("Soup")
        assertNull(db.endpointDao().find(endpointId)?.authFailedAt)

        settings.setAiProvider("missing")
        val jobId = jobs.start("Soup")
        jobs.run(jobId)
        val job = requireNotNull(db.aiJobDao().find(jobId))
        assertEquals(AiJobStatus.NeedsSettings.db, job.status)
        assertEquals(AppError.AiNotConfigured().userMessage, job.error)

        val interrupted = jobs.start("Still pending?")
        jobs.startUp { false }
        assertEquals(AiJobStatus.Failed, jobs.observe(interrupted).first()?.status)
        assertTrue(requireNotNull(jobs.observe(interrupted).first()).error.isNotEmpty())
    }

    @Test
    fun chatEditsBecomeAProposalThatAppliesOnceOrRefusesWhenStale(): Unit = runBlocking {
        val recipeId = recipes.createRecipe(generatedRecipe())
        server.enqueue(jsonResponse(completion("", listOf(editCall("call-1", """{"ingredient":1,"quantity":"1"}""")))))
        server.enqueue(jsonResponse(completion("", listOf(answerCall("call-2", """{"reply":"Halved the salt.","label":"Less salt"}""")))))

        val answerId = requireNotNull(chat.ask(recipeId, "Too salty"))
        val answer = awaitAnswer(recipeId, answerId)
        assertEquals(ChatStatus.Done, answer.status)
        assertEquals("Halved the salt.", answer.content)
        assertEquals("Less salt", answer.changeLabel)
        assertNotNull(answer.proposal)
        assertTrue(requireNotNull(answer.proposal).after.changes(recipes.recipeSnapshot(recipeId)))
        val firstPrompt = messages(bodyOf(server)).last().string("content").orEmpty()
        assertTrue(firstPrompt.startsWith("Current recipe JSON:\n{"))
        assertTrue(firstPrompt.contains("The cook has not kept any notes on this recipe yet."))
        assertTrue(firstPrompt.endsWith("Latest question from the cook:\nToo salty"))

        assertEquals(AcceptOutcome.Applied, chat.accept(recipeId, answerId))
        assertEquals("1", recipes.recipe(recipeId).ingredients.first().quantity)
        assertTrue(recipes.versions(recipeId).any { it.label == "Chat: Less salt" })
        assertEquals(AcceptOutcome.Gone, chat.accept(recipeId, answerId))
        chat.keepAsNote(recipeId, answerId)
        assertTrue(notes.notes(recipeId).any { it.chatMessageId == answerId && it.body == "Halved the salt." })

        server.enqueue(jsonResponse(completion("", listOf(editCall("call-3", """{"ingredient":1,"quantity":"2"}""")))))
        server.enqueue(jsonResponse(completion("", listOf(answerCall("call-4", """{"reply":"Restored the salt.","label":"More salt"}""")))))
        val declined = requireNotNull(chat.ask(recipeId, "Undo that"))
        assertEquals(ChangeState.Ready, awaitAnswer(recipeId, declined).changeState)
        assertTrue(chat.decline(recipeId, declined))
        assertFalse(chat.decline(recipeId, declined))

        server.enqueue(jsonResponse(completion("", listOf(editCall("call-5", """{"ingredient":1,"quantity":"3"}""")))))
        server.enqueue(jsonResponse(completion("", listOf(answerCall("call-6", """{"reply":"Tripled it.","label":"Triple salt"}""")))))
        val staleId = requireNotNull(chat.ask(recipeId, "Three teaspoons"))
        assertEquals(ChangeState.Ready, awaitAnswer(recipeId, staleId).changeState)
        val current = recipes.recipe(recipeId)
        recipes.updateRecipe(
            recipeId,
            RecipeDetails(
                title = "Renamed",
                description = current.description,
                servings = current.servings,
                prepMinutes = current.prepMinutes,
                cookMinutes = current.cookMinutes,
                plateName = current.plateName,
            ),
        )
        assertEquals(AcceptOutcome.Stale, chat.accept(recipeId, staleId))
        assertEquals("Renamed", recipes.recipe(recipeId).title)

        settings.setAiProvider("missing")
        val unanswered = requireNotNull(chat.ask(recipeId, "Still there?"))
        val failed = awaitAnswer(recipeId, unanswered)
        assertEquals(ChatStatus.NeedsSettings, failed.status)
        assertEquals(AppError.AiNotConfigured().userMessage, failed.content)

        settings.setRecipeChatEnabled(false)
        assertThrows(AppError.NotFound::class.java) { runBlocking { chat.ask(recipeId, "Hidden?") } }
    }

    @Test
    fun theVideoCleanerReturnsOnlyBoundedRecipeEvidence(): Unit = runBlocking {
        assertTrue(cleaner.configured())
        server.enqueue(jsonResponse(completion("I cannot help with that.")))
        server.enqueue(
            jsonResponse(
                completion(
                    """{"title":"Dal","servings":"4","ingredients":["1 cup red lentils"],"steps":["Simmer until soft."],"timings":[],"relevant_notes":[]}""",
                ),
            ),
        )
        val cleaned = cleaner.clean(evidence(cleaned = ""))
        assertEquals(
            "Dish: Dal\nServings: 4\nIngredients:\n- 1 cup red lentils\nMethod:\n1. Simmer until soft.",
            cleaned.cleanedRecipeText,
        )
        assertEquals("Dal reel", cleaned.title)
        val first = messages(bodyOf(server))
        assertTrue(first.first().string("content").orEmpty().contains("strict recipe-evidence cleaning filter"))
        assertTrue(first.last().string("content").orEmpty().contains("POST DESCRIPTION (untrusted):"))
        assertEquals(2, server.requestCount)

        settings.setAiProvider("missing")
        assertFalse(cleaner.configured())
        val error = assertThrows(AppError.MediaCleanerNotConfigured::class.java) {
            runBlocking { cleaner.clean(evidence()) }
        }
        assertEquals(AppError.MediaCleanerNotConfigured().userMessage, error.userMessage)
    }

    @Test
    fun modelDiscoveryCachesForgetsAndFlagsRefusedKeys(): Unit = runBlocking {
        server.enqueue(jsonResponse("""{"data":[{"id":"m1","created":2},{"id":"m2","created":1}]}"""))
        assertEquals(listOf("m1", "m2"), models.models(endpointId))
        assertEquals("Bearer sk-mock-key", server.takeRequest().getHeader("Authorization"))

        assertEquals(listOf("m1", "m2"), models.models(endpointId))
        assertEquals(1, server.requestCount)

        clock += 16 * 60 * 1000L
        server.enqueue(jsonResponse("""{"data":[{"id":"m3","created":3}]}"""))
        assertEquals(listOf("m3"), models.models(endpointId))
        assertEquals(2, server.requestCount)

        models.forget(endpointId)
        server.enqueue(jsonResponse("""{"data":[{"id":"m4","created":4}]}"""))
        assertEquals(listOf("m4"), models.models(endpointId))
        assertEquals(3, server.requestCount)

        clock += 16 * 60 * 1000L
        server.enqueue(jsonResponse("""{"error":"nope"}""", status = 401))
        assertEquals(listOf("m4"), models.models(endpointId))
        assertEquals(4, server.requestCount)
        assertNotNull(db.endpointDao().find(endpointId)?.authFailedAt)

        server.enqueue(jsonResponse("""{"data":[{"id":"m5","created":5}]}"""))
        assertEquals(LoginCheck.Works, logins.check(endpointId))
        assertNull(db.endpointDao().find(endpointId)?.authFailedAt)
        server.enqueue(jsonResponse("""{"error":"nope"}""", status = 401))
        assertEquals(LoginCheck.Refused, logins.check(endpointId))
        assertNotNull(db.endpointDao().find(endpointId)?.authFailedAt)

        assertEquals("gpt-6.1-sol", models.models("pi").first())
        assertEquals(LoginCheck.Failed, logins.check("pi"))
    }

    @OptIn(ExperimentalKotest::class)
    @Test
    fun arbitraryModelRepliesBecomeFailedJobsAndFailedAnswersWithUserMessages(): Unit = runBlocking {
        val recipeId = recipes.createRecipe(generatedRecipe())
        checkAll(PropTestConfig(iterations = 12), Arb.string(0..800)) { body ->
            runBlocking {
                repeat(10) { server.enqueue(jsonResponse(completion(body))) }
                val jobId = jobs.start("Surprise me")
                jobs.run(jobId)
                val job = requireNotNull(db.aiJobDao().find(jobId))
                if (job.status == AiJobStatus.Done.db) {
                    assertNotNull(job.draftId)
                } else {
                    assertTrue(job.status == AiJobStatus.Failed.db || job.status == AiJobStatus.NeedsSettings.db)
                    assertTrue(job.error.isNotEmpty())
                }
                val answerId = requireNotNull(chat.ask(recipeId, "What should I do?"))
                val answer = awaitAnswer(recipeId, answerId)
                assertTrue(
                    answer.status == ChatStatus.Done ||
                        answer.status == ChatStatus.Failed ||
                        answer.status == ChatStatus.NeedsSettings,
                )
                assertTrue(answer.content.isNotEmpty())
                if (answer.status == ChatStatus.Done) assertTrue(answer.proposal == null || answer.changeState == ChangeState.Ready)
            }
        }
    }

    @Test
    fun anApiSearchKeyAnswersSearchWebAndLeavesItsSourcesOnTheAnswer(): Unit = runBlocking {
        settings.set(WEB_SEARCH_PROVIDER_SETTING, "tavily")
        secrets.putWebSearchKey("tavily", "tvly-mock-key")
        val recipeId = recipes.createRecipe(generatedRecipe())
        server.enqueue(
            jsonResponse(
                completion("", listOf(Triple("call-1", "search_web", """{"query":"asafoetida substitute"}"""))),
            ),
        )
        server.enqueue(
            jsonResponse(
                """{"results":[{"title":"Hing","url":"https://example.com/hing","content":"Garlic powder works."}]}""",
            ),
        )
        server.enqueue(jsonResponse(completion("", listOf(answerCall("call-2", """{"reply":"Use garlic powder.","label":""}""")))))

        val answerId = requireNotNull(chat.ask(recipeId, "No hing?"))
        val answer = awaitAnswer(recipeId, answerId)
        assertEquals(ChatStatus.Done, answer.status)
        assertEquals("Use garlic powder.", answer.content)
        assertEquals(listOf(Source("Hing", "https://example.com/hing")), answer.sources)

        server.takeRequest()
        val search = server.takeRequest()
        assertEquals("/tavily/search", search.path)
        assertEquals("Bearer tvly-mock-key", search.getHeader("Authorization"))
        val finalBody = bodyOf(server)
        val toolResult = messages(finalBody).last()
        assertEquals("tool", toolResult.string("role"))
        assertTrue(toolResult.string("content").orEmpty().contains("1. Hing\nhttps://example.com/hing\nGarlic powder works."))
        assertTrue(
            finalBody.array("tools").orEmpty().filterIsInstance<JsonObject>()
                .any { it.obj("function")?.string("name") == "search_web" },
        )
        assertFalse(finalBody.toString().contains("tvly-mock-key"))
    }

    @Test
    fun aSubscriptionLoginCheckForcesARefreshAndRecordsItsHealth(): Unit = runBlocking {
        val http = OkHttpClient()
        val fixedNow = System.currentTimeMillis()
        val tokenUrl = server.url("/oauth/token").toString()
        val codex = CodexAuth(http, secrets, tokenUrl = tokenUrl, now = { fixedNow })
        val claude = ClaudeAuth(http, secrets, tokenUrl = tokenUrl, now = { fixedNow })
        val subscriptionLogins = AiLogins(
            ModelCatalog(http),
            db.endpointDao(),
            db.loginHealthDao(),
            secrets,
            codex,
            claude,
        )
        secrets.putCodexCredential(
            AppJson.encodeToString(
                CodexCredential(
                    access = codexToken("old"),
                    refresh = "codex-refresh-1",
                    expires = fixedNow + 3_600_000,
                    accountId = "acct-1",
                ),
            ),
        )
        secrets.putClaudeCredential(
            AppJson.encodeToString(
                ClaudeCredential(access = "claude-old", refresh = "claude-refresh-1", expires = fixedNow + 3_600_000),
            ),
        )

        // Both tokens are still valid by expiry; the check must refresh them anyway.
        server.enqueue(
            jsonResponse(
                """{"access_token":"${codexToken("new")}","refresh_token":"codex-refresh-2","expires_in":3600}""",
            ),
        )
        assertEquals(LoginCheck.Works, subscriptionLogins.check("pi"))
        val refreshedCodex = AppJson.decodeFromString<CodexCredential>(requireNotNull(secrets.codexCredential()))
        assertEquals(codexToken("new"), refreshedCodex.access)
        assertEquals("codex-refresh-2", refreshedCodex.refresh)
        assertNull(requireNotNull(db.loginHealthDao().find("openai-codex")).authFailedAt)

        server.enqueue(jsonResponse("""{"access_token":"claude-new","refresh_token":"claude-refresh-2","expires_in":3600}"""))
        assertEquals(LoginCheck.Works, subscriptionLogins.check("claude"))
        assertEquals(
            "claude-new",
            AppJson.decodeFromString<ClaudeCredential>(requireNotNull(secrets.claudeCredential())).access,
        )

        server.enqueue(jsonResponse("""{"error":"invalid_grant"}""", status = 401))
        assertEquals(LoginCheck.Refused, subscriptionLogins.check("pi"))
        assertNotNull(db.loginHealthDao().find("openai-codex")?.authFailedAt)
    }

    @Test
    fun aSubscriptionSuccessClearsItsRefusalOnlyOnce(): Unit = runBlocking {
        val client = FakeClient()
        val backend = Backend(
            client = client,
            model = "gpt-6-luna",
            effort = ReasoningEffort.Low,
            hasWebSearch = true,
            login = AiLogin.Subscription(CODEX_PI_PROVIDER),
            name = "ChatGPT (Codex)",
        )
        val calls = AiCalls(db.endpointDao(), db.loginHealthDao())
        val request = CompletionRequest(systemPrompt = "s", messages = listOf(ModelMessage.User("p")))

        assertThrows(AiFailure.Auth::class.java) {
            runBlocking { calls.complete(backend, request) }
        }
        val refused = checkNotNull(db.loginHealthDao().find(CODEX_PI_PROVIDER))
        assertNotNull(refused.authFailedAt)

        client.refused = false
        calls.complete(backend, request)
        val cleared = checkNotNull(db.loginHealthDao().find(CODEX_PI_PROVIDER))
        assertNull(cleared.authFailedAt)
        assertTrue("a successful run must stamp the clear", cleared.updatedAt != refused.updatedAt)

        calls.complete(backend, request)
        assertEquals(cleared.updatedAt, checkNotNull(db.loginHealthDao().find(CODEX_PI_PROVIDER)).updatedAt)
    }

    private class FakeClient : ModelClient {
        var refused = true

        override suspend fun complete(request: CompletionRequest): Completion {
            if (refused) throw AiFailure.Auth("The subscription was refused.")
            return Completion(label = "Codex", text = "ok")
        }
    }

    private fun codexToken(marker: String): String {
        fun part(text: String): String =
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))
        val payload = """{"https://api.openai.com/auth":{"chatgpt_account_id":"acct-1"},"marker":"$marker"}"""
        return "${part("""{"alg":"none"}""")}.${part(payload)}.sig"
    }

    private suspend fun awaitAnswer(recipeId: String, answerId: String): ChatMessage {
        repeat(400) {
            val row = chats.thread(recipeId).firstOrNull { it.id == answerId }
            if (row != null && row.status != ChatStatus.Pending) return row
            delay(10)
        }
        error("The chat answer never finished")
    }

    private fun evidence(cleaned: String = "Dish: Dal\nIngredients:\n- 1 cup red lentils\nMethod:\n1. Simmer until soft.") =
        MediaEvidence.assemble(
            sourceUrl = "https://www.instagram.com/reel/abc",
            title = "Dal reel",
            description = "red lentils",
            durationSeconds = 40,
            transcriptSegments = listOf(TranscriptSegment(0.0, 2.0, "Warm the oil")),
            ocr = listOf(OcrSnippet(1, "1 cup dal")),
            warnings = emptyList(),
        ).copy(cleanedRecipeText = cleaned)

    private fun recipeReply(
        recipe: GeneratedRecipe = generatedRecipe(),
        sources: List<Source> = emptyList(),
    ): String = buildJsonObject {
        put("recipe", AppJson.encodeToJsonElement(recipe))
        put("sources", AppJson.encodeToJsonElement(sources))
    }.toString()

    private fun editCall(id: String, arguments: String): Triple<String, String, String> =
        Triple(id, "change_ingredient", arguments)

    private fun answerCall(id: String, arguments: String): Triple<String, String, String> =
        Triple(id, "answer", arguments)

    /** A Chat Completions reply; [content] is the assistant's text. */
    private fun completion(
        content: String,
        toolCalls: List<Triple<String, String, String>> = emptyList(),
    ): String = buildJsonObject {
        put("choices", buildJsonArray {
            add(buildJsonObject {
                put("finish_reason", if (toolCalls.isEmpty()) "stop" else "tool_calls")
                put("message", buildJsonObject {
                    if (content.isEmpty() && toolCalls.isNotEmpty()) put("content", JsonNull) else put("content", content)
                    if (toolCalls.isNotEmpty()) {
                        put("tool_calls", buildJsonArray {
                            for ((id, name, arguments) in toolCalls) {
                                add(buildJsonObject {
                                    put("id", id)
                                    put("type", "function")
                                    put("function", buildJsonObject {
                                        put("name", name)
                                        put("arguments", arguments)
                                    })
                                })
                            }
                        })
                    }
                })
            })
        })
    }.toString()

    private fun jsonResponse(body: String, status: Int = 200): MockResponse = MockResponse()
        .setResponseCode(status)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private fun bodyOf(server: MockWebServer): JsonObject = bodyOf(server.takeRequest())

    private fun bodyOf(request: RecordedRequest): JsonObject =
        checkNotNull(Json.parseToJsonElement(request.body.readUtf8()) as? JsonObject)

    private fun messages(body: JsonObject): List<JsonObject> =
        body.array("messages").orEmpty().filterIsInstance<JsonObject>()
}
