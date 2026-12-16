package com.reciperepository.app.ui.onboarding

import android.content.Context
import android.os.Looper
import androidx.compose.foundation.text.input.TextFieldState
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.ai.PROVIDER_CLAUDE
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.flow.AiBackends
import com.reciperepository.app.ai.flow.AiCalls
import com.reciperepository.app.ai.flow.AiLogins
import com.reciperepository.app.ai.flow.AiSetup
import com.reciperepository.app.ai.flow.MediaCleaner
import com.reciperepository.app.ai.flow.ModelDiscovery
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.ai.oauth.CodexCredential
import com.reciperepository.app.ai.provider.ModelCatalog
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.domain.AppJson
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Onboarding's gate, resume and connect flows against the real Room database,
 * SecretStore, AiSetup and HTTP (MockWebServer), with the code and key inputs
 * kept in SecretInputs rather than the UI state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnboardingViewModelTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var secrets: SecretStore
    private lateinit var settings: SettingsRepository
    private lateinit var server: MockWebServer
    private lateinit var setup: AiSetup
    private val now = 1_700_000_000_000L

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
    fun gateShowsOnFreshInstallAndHidesOnceMarkedSeen() {
        val gate = OnboardingGateViewModel(setup, settings)
        await("fresh gate") { gate.state.value != OnboardingGateState.Loading }
        assertEquals(OnboardingGateState.Show, gate.state.value)
        assertFalse(runBlocking { settings.aiOnboardingDone() })

        gate.onboardingFinished()
        assertEquals(OnboardingGateState.Hidden, gate.state.value)

        runBlocking { settings.setAiOnboardingDone(true) }
        val later = OnboardingGateViewModel(setup, settings)
        await("seen gate") { later.state.value != OnboardingGateState.Loading }
        assertEquals(OnboardingGateState.Hidden, later.state.value)
    }

    @Test
    fun gateHidesAndMarksSeenForAnExistingSubscription() {
        runBlocking {
            secrets.putCodexCredential(
                AppJson.encodeToString(
                    CodexCredential(
                        access = "access",
                        refresh = "refresh",
                        expires = now + 3_600_000,
                        accountId = "acct",
                    ),
                ),
            )
        }
        val gate = OnboardingGateViewModel(setup, settings)
        await("connected gate") { gate.state.value != OnboardingGateState.Loading }
        assertEquals(OnboardingGateState.Hidden, gate.state.value)
        assertTrue(runBlocking { settings.aiOnboardingDone() })
    }

    @Test
    fun gateHidesAndMarksSeenForAnExistingEndpoint() {
        runBlocking {
            setup.addEndpoint("custom-openai", "http://127.0.0.1:1/v1", "sk-test-12345678", "")
        }
        val gate = OnboardingGateViewModel(setup, settings)
        await("endpoint gate") { gate.state.value != OnboardingGateState.Loading }
        assertEquals(OnboardingGateState.Hidden, gate.state.value)
        assertTrue(runBlocking { settings.aiOnboardingDone() })
    }

    @Test
    fun apiFlowValidatesThenConnectsAndActivatesTheEndpoint() {
        val viewModel = viewModel(OnboardingMode.FirstRun)
        await("load") { !viewModel.state.value.loading }
        assertEquals(OnboardingStep.Welcome, viewModel.state.value.step)

        viewModel.getStarted()
        assertEquals(OnboardingStep.Provider, viewModel.state.value.step)
        viewModel.selectProvider(OnboardingProvider.Api)
        viewModel.continueFromProvider()
        assertEquals(OnboardingStep.Connect, viewModel.state.value.step)
        assertEquals(OnboardingProvider.Api, viewModel.state.value.provider)
        await("choice saved") { runBlocking { settings.aiOnboardingChoice() == "api:openai" } }

        viewModel.selectApiPreset("custom-openai")
        await("preset saved") { runBlocking { settings.aiOnboardingChoice() == "api:custom-openai" } }
        viewModel.updateApiBaseUrl("localhost:11434")
        type(viewModel.secrets.endpointKey, "sk-test-12345678")
        viewModel.connectApi()
        await("url error") { viewModel.state.value.api.failure != null }
        val failure = viewModel.state.value.api.failure
        assertTrue(failure is OnboardingFailure.Message)
        assertEquals(
            "Server URL must be a web address starting with http:// or https://, such as https://api.example.com/v1.",
            (failure as OnboardingFailure.Message).text,
        )
        assertFalse(viewModel.state.value.api.busy)
        assertEquals(OnboardingStep.Connect, viewModel.state.value.step)

        val base = server.url("/v1").toString().trimEnd('/')
        viewModel.updateApiBaseUrl(base)
        viewModel.updateApiModel("mock-model")
        viewModel.connectApi()
        await("connected") { viewModel.state.value.step == OnboardingStep.Done }

        val state = viewModel.state.value
        val endpoint = runBlocking { db.endpointDao().all().single() }
        assertEquals(OnboardingProvider.Api, state.connected?.provider)
        assertEquals(server.url("/").host + ":" + server.port, state.connected?.name)
        assertTrue(state.apiConnected)
        assertTrue(viewModel.secrets.endpointKey.text.isEmpty())
        assertEquals("mock-model", endpoint.model)
        assertEquals(base, endpoint.baseUrl)
        runBlocking {
            assertEquals(endpoint.id, settings.aiProvider())
            assertEquals("sk-test-12345678", secrets.apiKey(endpoint.id))
            assertTrue(settings.aiOnboardingDone())
            assertNull(settings.aiOnboardingChoice())
        }

        viewModel.setUpAnotherProvider()
        assertEquals(OnboardingStep.Provider, viewModel.state.value.step)
        assertNull(viewModel.state.value.connected)
    }

    @Test
    fun claudeFlowNeedsACodeThenConnectsAndActivatesClaude() {
        val viewModel = viewModel(OnboardingMode.FirstRun)
        await("load") { !viewModel.state.value.loading }
        viewModel.getStarted()
        viewModel.selectProvider(OnboardingProvider.Claude)
        viewModel.continueFromProvider()
        await("claude flow") {
            viewModel.state.value.step == OnboardingStep.Connect && viewModel.state.value.claude.signIn != null
        }
        await("choice saved") { runBlocking { settings.aiOnboardingChoice() == "claude" } }
        assertTrue(viewModel.secrets.claudeCode.text.isEmpty())

        viewModel.connectClaude()
        await("missing code") { viewModel.state.value.claude.failure != null }
        assertEquals(OnboardingFailure.ClaudeCodeMissing, viewModel.state.value.claude.failure)
        assertFalse(viewModel.state.value.claude.connecting)

        server.enqueue(
            json("""{"access_token":"claude-access","refresh_token":"claude-refresh","expires_in":7200}"""),
        )
        type(viewModel.secrets.claudeCode, "claude-code-123")
        viewModel.connectClaude()
        await("claude connected") { viewModel.state.value.step == OnboardingStep.Done }

        val state = viewModel.state.value
        assertEquals(OnboardingProvider.Claude, state.connected?.provider)
        assertTrue(state.claudeConnected)
        assertTrue(viewModel.secrets.claudeCode.text.isEmpty())
        runBlocking {
            assertNotNull(secrets.claudeCredential())
            assertEquals(PROVIDER_CLAUDE, settings.aiProvider())
            assertTrue(settings.aiOnboardingDone())
            assertNull(settings.aiOnboardingChoice())
        }
    }

    @Test
    fun codexFlowShowsDeviceCodePollsAndActivatesCodex() {
        val endpointId = runBlocking {
            setup.addEndpoint("custom-openai", "http://127.0.0.1:1/v1", "sk-test-12345678", "")
        }
        runBlocking { assertEquals(endpointId, settings.aiProvider()) }

        server.enqueue(json("""{"device_auth_id":"d1","user_code":"CODE-1","interval":0}"""))
        val viewModel = viewModel(OnboardingMode.FirstRun)
        await("load") { !viewModel.state.value.loading }
        viewModel.getStarted()
        viewModel.selectProvider(OnboardingProvider.Codex)
        viewModel.continueFromProvider()
        await("device code") { viewModel.state.value.codex is CodexFlow.Waiting }

        val waiting = viewModel.state.value.codex as CodexFlow.Waiting
        assertEquals("CODE-1", waiting.signIn.userCode)
        assertEquals("https://auth.openai.com/codex/device", waiting.signIn.verificationUrl)
        await("choice saved") { runBlocking { settings.aiOnboardingChoice() == "pi" } }

        server.enqueue(json("""{"error":"deviceauth_authorization_pending"}""", status = 403))
        server.enqueue(json("""{"authorization_code":"ac1","code_verifier":"v1"}"""))
        server.enqueue(
            json("""{"access_token":"${accountJwt()}","refresh_token":"r1","expires_in":3600}"""),
        )
        await("codex connected", timeoutMillis = 20_000) {
            viewModel.state.value.step == OnboardingStep.Done
        }

        val state = viewModel.state.value
        assertEquals(OnboardingProvider.Codex, state.connected?.provider)
        assertTrue(state.codexConnected)
        runBlocking {
            assertNotNull(secrets.codexCredential())
            assertEquals(PROVIDER_CODEX, settings.aiProvider())
            assertTrue(settings.aiOnboardingDone())
            assertNull(settings.aiOnboardingChoice())
        }
    }

    @Test
    fun skipRemembersChoiceAndReopenResumesInConnect() {
        val viewModel = viewModel(OnboardingMode.FirstRun)
        await("load") { !viewModel.state.value.loading }
        viewModel.getStarted()
        viewModel.selectProvider(OnboardingProvider.Claude)
        viewModel.continueFromProvider()
        await("connect") {
            viewModel.state.value.step == OnboardingStep.Connect && viewModel.state.value.claude.signIn != null
        }
        await("choice saved") { runBlocking { settings.aiOnboardingChoice() == "claude" } }

        viewModel.skip()
        await("skipped") { viewModel.state.value.exit == OnboardingExit.Skipped }
        runBlocking {
            assertTrue(settings.aiOnboardingDone())
            assertEquals("claude", settings.aiOnboardingChoice())
        }

        val reopened = viewModel(OnboardingMode.Reopen)
        await("reopen load") { !reopened.state.value.loading }
        assertEquals(OnboardingStep.Connect, reopened.state.value.step)
        assertEquals(OnboardingProvider.Claude, reopened.state.value.provider)
        assertNotNull(reopened.state.value.claude.signIn)

        reopened.back()
        await("back to provider") { reopened.state.value.step == OnboardingStep.Provider }
        await("choice cleared") { runBlocking { settings.aiOnboardingChoice() == null } }
        assertTrue(reopened.secrets.claudeCode.text.isEmpty())

        val freshReopen = viewModel(OnboardingMode.Reopen)
        await("fresh reopen load") { !freshReopen.state.value.loading }
        assertEquals(OnboardingStep.Provider, freshReopen.state.value.step)
        assertEquals(OnboardingProvider.Codex, freshReopen.state.value.provider)
    }

    @Test
    fun finishFromSuccessClearsResumePointAndReportsCompleted() {
        val viewModel = viewModel(OnboardingMode.FirstRun)
        await("load") { !viewModel.state.value.loading }
        viewModel.getStarted()
        viewModel.selectProvider(OnboardingProvider.Api)
        viewModel.continueFromProvider()
        await("connect") { viewModel.state.value.step == OnboardingStep.Connect }
        viewModel.selectApiPreset("openai")
        type(viewModel.secrets.endpointKey, "sk-test-12345678")
        viewModel.connectApi()
        await("done") { viewModel.state.value.step == OnboardingStep.Done }

        viewModel.finish()
        await("finished") { viewModel.state.value.exit == OnboardingExit.Completed }
        runBlocking {
            assertTrue(settings.aiOnboardingDone())
            assertNull(settings.aiOnboardingChoice())
        }
    }

    private fun viewModel(mode: OnboardingMode): OnboardingViewModel =
        OnboardingViewModel(setup, settings, mode)

    private fun aiSetup(): AiSetup {
        val http = OkHttpClient()
        val catalog = ModelCatalog(http)
        val codexAuth = CodexAuth(
            http,
            secrets,
            tokenUrl = server.url("/token").toString(),
            userCodeUrl = server.url("/usercode").toString(),
            deviceTokenUrl = server.url("/device-token").toString(),
            now = { now },
        )
        val claudeAuth = ClaudeAuth(
            http,
            secrets,
            tokenUrl = server.url("/token").toString(),
            now = { now },
        )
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

    private fun type(field: TextFieldState, text: String) {
        field.edit { replace(0, length, text) }
    }

    /** Idles Robolectric's main looper while real IO threads answer, advancing delayed polls. */
    private fun await(message: String, timeoutMillis: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (!predicate()) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            if (System.currentTimeMillis() > deadline) fail("Timed out waiting for $message")
            Thread.sleep(2)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
