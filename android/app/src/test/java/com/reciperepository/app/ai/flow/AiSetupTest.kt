package com.reciperepository.app.ai.flow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.ai.PROVIDER_CLAUDE
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.ClaudeCredential
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.ai.oauth.CodexCredential
import com.reciperepository.app.ai.provider.ModelCatalog
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.ReasoningEffort
import com.reciperepository.app.domain.stamp
import io.kotest.property.Arb
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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

/**
 * The Settings service against real Room, SecretStore and HTTP: endpoint
 * add/delete naming and fallbacks, the one-form provider save, search keys,
 * and the Codex device flow from pending to connected.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiSetupTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var secrets: SecretStore
    private lateinit var settings: SettingsRepository
    private lateinit var server: MockWebServer
    private lateinit var setup: AiSetup
    private var now = 1_700_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = testDatabase(context)
        secrets = TestSecrets.create(context)
        settings = SettingsRepository(db)
        server = MockWebServer().also { it.start() }
        setup = aiSetup()
    }

    @After
    fun tearDown() {
        server.shutdown()
        db.close()
    }

    @Test
    fun endpointsAreAddedNamedAndRemovedAsOnTheServer(): Unit = runBlocking {
        val unknown = assertThrows(AppError.BadRequest::class.java) {
            runBlocking { setup.addEndpoint("nope", "", "key", "") }
        }
        assertEquals("Choose an AI provider.", unknown.userMessage)

        val noUrl = assertThrows(AppError.BadRequest::class.java) {
            runBlocking { setup.addEndpoint(CUSTOM_OPENAI, "", "", "") }
        }
        assertEquals("Server URL is required.", noUrl.userMessage)

        val badUrl = assertThrows(AppError.BadRequest::class.java) {
            runBlocking { setup.addEndpoint(CUSTOM_OPENAI, "localhost:11434", "", "") }
        }
        assertEquals(
            "Server URL must be a web address starting with http:// or https://, such as https://api.example.com/v1.",
            badUrl.userMessage,
        )

        val keylessNamed = assertThrows(AppError.BadRequest::class.java) {
            runBlocking { setup.addEndpoint("openai", "", "  ", "") }
        }
        assertEquals("Enter the API key.", keylessNamed.userMessage)

        val badKey = assertThrows(AppError.BadRequest::class.java) {
            runBlocking { setup.addEndpoint(CUSTOM_OPENAI, "https://example.com/v1", "key with spaces", "") }
        }
        assertEquals(
            "That does not look like an API key: paste the key alone, without spaces.",
            badKey.userMessage,
        )

        val base = server.url("/v1").toString().trimEnd('/')
        val first = setup.addEndpoint(CUSTOM_OPENAI, "$base/", "sk-test-12345678", "llama3.3")
        val second = setup.addEndpoint(CUSTOM_OPENAI, base, "sk-other-87654321", "")
        val host = server.url("/").host + ":" + server.port
        val snapshot = setup.snapshot()
        assertEquals(setOf(first, second), snapshot.endpoints.map { it.id }.toSet())
        assertEquals(listOf(host, "$host 2"), snapshot.endpoints.map { it.name }.sorted())
        assertEquals(second, settings.aiProvider())
        val firstSetup = snapshot.endpoints.first { it.id == first }
        assertEquals("••••5678", firstSetup.keyMasked)
        assertEquals("llama3.3", firstSetup.model)
        assertFalse(firstSetup.hasWebSearch)
        assertTrue(firstSetup.configured)
        assertEquals(base, db.endpointDao().find(first)?.baseUrl)

        // A keyless OpenAI-compatible server is allowed; a keyless named one is not.
        val keyless = setup.addEndpoint(CUSTOM_OPENAI, "https://localhost:11434/v1", "", "")
        assertNotNull(db.endpointDao().find(keyless))
        assertNull(secrets.apiKey(keyless))

        settings.setAiProvider(first)
        settings.setMediaCleanerProvider(first)
        settings.setMediaCleanerModel("llama3.3")
        setup.deleteEndpoint(first)
        assertNull(db.endpointDao().find(first))
        assertNull(secrets.apiKey(first))
        assertEquals(PROVIDER_CODEX, settings.aiProvider())
        assertNull(settings.mediaCleanerProvider())
        assertNull(settings.mediaCleanerModel())
        assertEquals(setOf(second, keyless), setup.snapshot().endpoints.map { it.id }.toSet())
    }

    @Test
    fun providerCleanerSearchAndSignOutFollowTheServer(): Unit = runBlocking {
        val endpoint = setup.addEndpoint(CUSTOM_OPENAI, server.url("/v1").toString(), "sk-test-12345678", "mock-model")

        val missingClaude = assertThrows(AppError.BadRequest::class.java) {
            runBlocking { setup.saveAiSettings(PROVIDER_CLAUDE, "claude-sonnet-5-5", ReasoningEffort.Low) }
        }
        assertEquals("Connect your Claude subscription before selecting it.", missingClaude.userMessage)

        setup.saveAiSettings(PROVIDER_CODEX, "gpt-6-luna", ReasoningEffort.High)
        assertEquals(PROVIDER_CODEX, settings.aiProvider())
        assertEquals("gpt-6-luna", settings.codexModel())
        assertEquals(ReasoningEffort.High, settings.reasoningEffort())

        setup.saveAiSettings(endpoint, "any-model-id", ReasoningEffort.Medium)
        assertEquals("any-model-id", db.endpointDao().find(endpoint)?.model)
        assertEquals(ReasoningEffort.Medium, settings.reasoningEffort())

        val unknownEndpoint = assertThrows(AppError.BadRequest::class.java) {
            runBlocking { setup.saveAiSettings("missing-endpoint", "", ReasoningEffort.Low) }
        }
        assertEquals("Choose a saved API endpoint.", unknownEndpoint.userMessage)

        val unknownCleaner = assertThrows(AppError.BadRequest::class.java) {
            runBlocking { setup.saveCleaner("missing-endpoint", "") }
        }
        assertEquals("Choose a provider for the video cleaner.", unknownCleaner.userMessage)
        setup.saveCleaner(endpoint, "mock-model")
        assertEquals(endpoint, settings.mediaCleanerProvider())
        assertEquals("mock-model", settings.mediaCleanerModel())
        setup.saveCleaner("", "")
        assertNull(settings.mediaCleanerProvider())
        assertNull(settings.mediaCleanerModel())

        val unknownSearch = assertThrows(AppError.BadRequest::class.java) {
            runBlocking { setup.addWebSearchKey("nope", "key") }
        }
        assertEquals("Choose a search provider.", unknownSearch.userMessage)
        val emptySearch = assertThrows(AppError.BadRequest::class.java) {
            runBlocking { setup.addWebSearchKey("brave", " ") }
        }
        assertEquals("Enter the search API key.", emptySearch.userMessage)
        val badSearch = assertThrows(AppError.BadRequest::class.java) {
            runBlocking { setup.addWebSearchKey("brave", "brave key") }
        }
        assertEquals(
            "That does not look like a search API key: paste the key alone, without spaces.",
            badSearch.userMessage,
        )

        setup.addWebSearchKey("exa", "exa-key-12345678")
        assertEquals(WebSearchSetup("exa", "••••5678"), setup.snapshot().webSearch)
        assertEquals("exa-key-12345678", secrets.webSearchKey("exa"))
        setup.removeWebSearchKey()
        assertEquals(WebSearchSetup(), setup.snapshot().webSearch)
        assertNull(secrets.webSearchKey("exa"))

        // A Claude login can be selected once its credential exists; the catalogue validates the model.
        secrets.putClaudeCredential(
            AppJson.encodeToString(ClaudeCredential(access = "claude-access", refresh = "refresh", expires = now + 1_000)),
        )
        val unsupported = assertThrows(AppError.BadRequest::class.java) {
            runBlocking { setup.saveAiSettings(PROVIDER_CLAUDE, "not-a-claude-model", ReasoningEffort.Low) }
        }
        assertEquals("Choose a supported Claude model.", unsupported.userMessage)
        setup.saveAiSettings(PROVIDER_CLAUDE, "claude-sonnet-5-5", ReasoningEffort.Low)
        assertEquals(PROVIDER_CLAUDE, settings.aiProvider())
        assertEquals("claude-sonnet-5-5", settings.claudeModel())

        // Disconnecting the active Claude login falls back to Codex while Codex is connected.
        assertFalse(setup.snapshot().codex.configured)
        secrets.putCodexCredential(
            AppJson.encodeToString(
                CodexCredential(
                    access = "access",
                    refresh = "refresh",
                    expires = now + 1_000,
                    accountId = "acct",
                ),
            ),
        )
        db.loginHealthDao().record("anthropic", stamp(), stamp())
        assertTrue(setup.snapshot().claude.refused)
        setup.disconnect(PROVIDER_CLAUDE)
        assertNull(secrets.claudeCredential())
        assertNull(db.loginHealthDao().find("anthropic")?.authFailedAt)
        assertEquals(PROVIDER_CODEX, settings.aiProvider())
        assertTrue(setup.snapshot().codex.configured)
    }

    @Test
    fun codexDeviceFlowPollsToConnectedAndExpires(): Unit = runBlocking {
        db.loginHealthDao().record("openai-codex", stamp(), stamp())
        assertNotNull(db.loginHealthDao().find("openai-codex")?.authFailedAt)

        server.enqueue(deviceCode())
        val signIn = setup.startCodex()
        assertEquals("CODE-1", signIn.userCode)
        assertEquals("https://auth.openai.com/codex/device", signIn.verificationUrl)
        assertEquals(5_000L, signIn.intervalMillis)
        assertEquals(now + 15 * 60 * 1000L, signIn.expiresAtMillis)

        server.enqueue(json("""{"error":"deviceauth_authorization_pending"}""", status = 403))
        assertEquals(CodexPoll.Pending, setup.pollCodex(signIn))

        server.enqueue(json("""{"authorization_code":"ac1","code_verifier":"v1"}"""))
        server.enqueue(json("""{"access_token":"${accountJwt()}", "refresh_token":"r1", "expires_in":3600}"""))
        assertEquals(CodexPoll.Complete, setup.pollCodex(signIn))
        assertTrue(setup.snapshot().codex.configured)
        assertNull(db.loginHealthDao().find("openai-codex")?.authFailedAt)
        assertNotNull(secrets.codexCredential())

        server.enqueue(deviceCode())
        val expiring = setup.startCodex()
        now = expiring.expiresAtMillis + 1
        assertEquals(CodexPoll.Expired, setup.pollCodex(expiring))

        MockWebServer().use { dead ->
            dead.start()
            val offline = aiSetup(dead)
            dead.enqueue(deviceCode())
            val unreachable = offline.startCodex()
            dead.shutdown()
            assertEquals(CodexPoll.Unreachable, offline.pollCodex(unreachable))
        }
    }

    @Test
    fun baseUrlParsingNeverThrowsAndOnlyAcceptsHttpUrls(): Unit = runBlocking {
        checkAll(Arb.string(0..300)) { input ->
            val parsed = runCatching { parseBaseUrl(input) }
            assertTrue("parseBaseUrl threw on ${input.take(40)}", parsed.isSuccess)
            val url = parsed.getOrNull() ?: return@checkAll
            assertTrue(url.startsWith("http://") || url.startsWith("https://"))
            assertFalse(url.toHttpUrlOrNull()?.host.isNullOrEmpty())
            assertEquals(url, parseBaseUrl(url))
        }
    }

    private fun aiSetup(web: MockWebServer = server): AiSetup {
        val http = OkHttpClient()
        val catalog = ModelCatalog(http)
        val codexAuth = CodexAuth(
            http,
            secrets,
            tokenUrl = web.url("/token").toString(),
            userCodeUrl = web.url("/usercode").toString(),
            deviceTokenUrl = web.url("/device-token").toString(),
            now = { now },
        )
        val claudeAuth = ClaudeAuth(http, secrets, tokenUrl = web.url("/token").toString(), now = { now })
        val backends = AiBackends(http, settings, db.endpointDao(), secrets, codexAuth, claudeAuth)
        return AiSetup(
            settings = settings,
            secrets = secrets,
            endpointDao = db.endpointDao(),
            health = db.loginHealthDao(),
            discovery = ModelDiscovery(catalog, db.endpointDao(), secrets, now = { now }),
            logins = AiLogins(catalog, db.endpointDao(), db.loginHealthDao(), secrets, codexAuth, claudeAuth),
            cleaner = MediaCleaner(backends, AiCalls(db.endpointDao(), db.loginHealthDao()), settings),
            codexAuth = codexAuth,
            claudeAuth = claudeAuth,
            now = { now },
        )
    }

    private fun deviceCode(): MockResponse =
        json("""{"device_auth_id":"d1","user_code":"CODE-1","interval":5}""")

    private fun accountJwt(): String {
        fun part(text: String): String =
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))
        val payload = """{"https://api.openai.com/auth":{"chatgpt_account_id":"acct-1"}}"""
        return "${part("""{"alg":"none"}""")}.${part(payload)}.sig"
    }

    private fun json(body: String, status: Int = 200): MockResponse = MockResponse()
        .setResponseCode(status)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private companion object {
        const val CUSTOM_OPENAI = "custom-openai"
    }
}
