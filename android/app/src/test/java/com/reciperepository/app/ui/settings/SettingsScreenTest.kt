package com.reciperepository.app.ui.settings

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.ai.flow.AiBackends
import com.reciperepository.app.ai.flow.AiCalls
import com.reciperepository.app.ai.flow.AiLogins
import com.reciperepository.app.ai.flow.AiSetup
import com.reciperepository.app.ai.flow.MediaCleaner
import com.reciperepository.app.ai.flow.ModelDiscovery
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.ai.provider.ModelCatalog
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.repo.AI_PROVIDER_CODEX
import com.reciperepository.app.data.repo.DisplaySettings
import com.reciperepository.app.data.repo.MeasurementSystem
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.repo.ThemeMode
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.ui.theme.RecipeTheme
import java.time.Duration
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The Settings journey through the real ViewModel, an in-memory Room database,
 * TestSecrets and an OpenAI-compatible endpoint on MockWebServer: choices save
 * as they change (no Save taps), typed forms submit from their card, and the AI
 * choice falls back to Codex when its endpoint is removed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class SettingsScreenTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var db: AppDatabase
    private lateinit var secrets: SecretStore
    private lateinit var settings: SettingsRepository
    private lateinit var server: MockWebServer
    private lateinit var viewModel: SettingsViewModel

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = testDatabase(context)
        secrets = TestSecrets.create(context)
        settings = SettingsRepository(db)
        server = MockWebServer().also { it.start() }
        val http = OkHttpClient()
        val catalog = ModelCatalog(http)
        val codexAuth = CodexAuth(http, secrets)
        val claudeAuth = ClaudeAuth(http, secrets)
        val endpoints = db.endpointDao()
        val health = db.loginHealthDao()
        val setup = AiSetup(
            settings = settings,
            secrets = secrets,
            endpointDao = endpoints,
            health = health,
            discovery = ModelDiscovery(catalog, endpoints, secrets),
            logins = AiLogins(catalog, endpoints, health, secrets, codexAuth, claudeAuth),
            cleaner = MediaCleaner(
                AiBackends(http, settings, endpoints, secrets, codexAuth, claudeAuth),
                AiCalls(endpoints, health),
                settings,
            ),
            codexAuth = codexAuth,
            claudeAuth = claudeAuth,
        )
        viewModel = SettingsViewModel(setup, settings)
    }

    @After
    fun tearDown() {
        server.shutdown()
        db.close()
    }

    @Test
    fun settingsJourneyConfiguresAnEndpointAndFallsBackWhenItIsRemoved() {
        showSettings()
        awaitText("AI provider")

        compose.onNodeWithTag("settings-preset").performScrollTo().performClick()
        compose.onNodeWithText("Other server (OpenAI-compatible)").performClick()
        compose.onNodeWithTag("settings-base-url").performScrollTo().performTextInput("localhost:11434")
        compose.onNodeWithTag("settings-api-key").performTextInput("sk-test-12345678")
        compose.onNodeWithText("Add and use").performScrollTo().performClick()
        awaitText(
            "Server URL must be a web address starting with http:// or https://, such as https://api.example.com/v1.",
        )
        awaitSnackbarGone()

        server.enqueue(
            json("""{"data":[{"id":"mock-model-sol","created":1},{"id":"mock-model-luna","created":2}]}"""),
        )
        compose.onNodeWithTag("settings-base-url").performScrollTo().performTextClearance()
        compose.onNodeWithTag("settings-base-url").performTextInput(server.url("/v1").toString().trimEnd('/'))
        compose.onNodeWithText("Add and use").performScrollTo().performClick()
        awaitText("Provider added.")
        awaitSnackbarGone()

        val endpointId = runBlocking { db.endpointDao().all().single().id }
        val name = server.url("/").host + ":" + server.port
        awaitText(name)
        compose.onNodeWithText("key ••••5678").assertExists()
        runBlocking {
            assertEquals(endpointId, settings.aiProvider())
            assertEquals(server.url("/v1").toString().trimEnd('/'), db.endpointDao().find(endpointId)?.baseUrl)
            assertEquals("sk-test-12345678", secrets.apiKey(endpointId))
        }

        compose.onNodeWithTag("settings-ai-model-menu").performScrollTo().performClick()
        awaitText("mock-model-luna")
        compose.onNodeWithText("mock-model-luna").performClick()
        awaitText("Settings saved.")
        awaitSnackbarGone()
        runBlocking { assertEquals("mock-model-luna", db.endpointDao().find(endpointId)?.model) }

        compose.onNodeWithText("Imperial (cups, oz, °F)").performScrollTo().performClick()
        awaitText("Units saved.")
        awaitSnackbarGone()
        runBlocking { assertEquals(MeasurementSystem.Imperial, settings.measurementSystem()) }

        compose.onNodeWithText("Show the recipe chat").performScrollTo().performClick()
        awaitText("Recipe chat saved.")
        awaitSnackbarGone()
        runBlocking { assertFalse(settings.recipeChatEnabled()) }

        compose.onNodeWithText("Dark").performScrollTo().performClick()
        awaitText("Display saved.")
        awaitSnackbarGone()
        awaitStored { settings.displaySettings() == DisplaySettings(ThemeMode.Dark, dynamicColour = false) }
        compose.onNodeWithText("Dynamic colour").performScrollTo().performClick()
        awaitText("Display saved.")
        awaitSnackbarGone()
        runBlocking {
            assertEquals(
                DisplaySettings(ThemeMode.Dark, dynamicColour = true),
                settings.observeDisplaySettings().first(),
            )
        }

        compose.onNodeWithTag("settings-web-search-key")
            .performScrollTo()
            .performTextInput("brave-key-98765432")
        compose.onNodeWithText("Save search key").performScrollTo().performClick()
        awaitText("Search key saved.")
        awaitSnackbarGone()
        compose.onNodeWithText("key ••••5432").assertExists()
        runBlocking {
            assertEquals("brave", settings.value("web_search_provider"))
            assertEquals("brave-key-98765432", secrets.webSearchKey("brave"))
        }
        compose.onNodeWithTag("settings-web-search-remove").performScrollTo().performClick()
        awaitText("Search key removed.")
        awaitSnackbarGone()
        runBlocking {
            assertNull(settings.value("web_search_provider"))
            assertNull(secrets.webSearchKey("brave"))
        }

        compose.onNodeWithContentDescription("Remove $name").performScrollTo().performClick()
        compose.onNodeWithText("Remove $name and its API key?").assertExists()
        compose.onNodeWithText("Remove provider").performClick()
        awaitText("Provider removed.")
        awaitSnackbarGone()
        runBlocking {
            assertEquals(AI_PROVIDER_CODEX, settings.aiProvider())
            assertTrue(db.endpointDao().all().isEmpty())
        }
        compose.onNodeWithText(name).assertDoesNotExist()
        compose.onNodeWithTag("settings-provider-pi").assertIsSelected()
    }

    private fun showSettings() {
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                val state by viewModel.state.collectAsStateWithLifecycle()
                SettingsScreen(state = state, actions = viewModel.actions({}, {}))
            }
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 10_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            compose.mainClock.advanceTimeBy(50)
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    /** Waits for the snackbar to time out so it cannot swallow the next tap. */
    private fun awaitSnackbarGone() {
        compose.waitUntil(timeoutMillis = 10_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            compose.mainClock.advanceTimeBy(50)
            compose.onAllNodesWithTag("settings-snackbar").fetchSemanticsNodes().isEmpty()
        }
        compose.waitForIdle()
    }

    private fun awaitStored(predicate: suspend () -> Boolean) {
        compose.waitUntil(timeoutMillis = 10_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            runBlocking { predicate() }
        }
        compose.waitForIdle()
    }

    private fun json(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)
}
