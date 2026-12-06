package com.reciperepository.app.ui.chat

import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.R
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.ai.OPENAI_COMPATIBLE_SPEC
import com.reciperepository.app.ai.flow.AiBackends
import com.reciperepository.app.ai.flow.AiCalls
import com.reciperepository.app.ai.flow.RecipeChat
import com.reciperepository.app.ai.flow.WEB_SEARCH_PROVIDER_SETTING
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.ai.search.WebSearch
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.EndpointEntity
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.repo.ChatRepository
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.NoteRepository
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.ui.theme.RecipeTheme
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
 * The chat's whole journey through the real ViewModel, a real in-memory Room
 * library, and the real [RecipeChat] answering from a mock OpenAI-compatible
 * endpoint: ask with a web source, keep the answer, accept a diff, clear.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ChatScreenTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var server: MockWebServer
    private lateinit var secrets: SecretStore
    private lateinit var settings: SettingsRepository
    private lateinit var recipes: RecipeRepository
    private lateinit var chats: ChatRepository
    private lateinit var notes: NoteRepository
    private lateinit var chat: RecipeChat
    private lateinit var scope: CoroutineScope
    private lateinit var viewModel: ChatViewModel
    private lateinit var recipeId: String

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        val images = ImageStore(context)
        recipes = RecipeRepository(db, images)
        chats = ChatRepository(db, recipes)
        notes = NoteRepository(db, images)
        settings = SettingsRepository(db)
        secrets = TestSecrets.create(context)
        server = MockWebServer().also { it.start() }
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
        settings.set(WEB_SEARCH_PROVIDER_SETTING, "tavily")
        secrets.putWebSearchKey("tavily", "tvly-mock-key")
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
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        chat = RecipeChat(
            scope,
            backends,
            calls,
            settings,
            secrets,
            WebSearch(http, mapOf("tavily" to server.url("/tavily").toString().trimEnd('/'))),
            chats,
            recipes,
            notes,
        )
        recipeId = recipes.createRecipe(generatedRecipe())
        viewModel = ChatViewModel(recipeId, chat, chats, recipes, settings)
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
        db.close()
        clearImages(context)
    }

    @Test
    fun chatAnswersWithASourceThenKeepsAcceptsAndClears() {
        val opened = mutableListOf<String>()
        showPanel(onOpenUrl = { opened += it })

        // Ask a question the model looks up, so the answer carries a SourceChip.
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
        server.enqueue(
            jsonResponse(
                completion(
                    "",
                    listOf(
                        answerCall(
                            "call-2",
                            """{"reply":"Use garlic powder.","label":"","sources":[{"title":"Hing","url":"https://example.com/hing"}]}""",
                        ),
                    ),
                ),
            ),
        )
        compose.onNode(hasSetTextAction()).performTextInput("No hing?")
        compose.onNodeWithText("Ask").performClick()
        awaitText("Use garlic powder.")
        awaitText("Hing")
        compose.onNodeWithText("Hing").performClick()
        assertEquals(listOf("https://example.com/hing"), opened)

        // Keep the answer as a note.
        compose.onNodeWithText("Keep as note").performClick()
        awaitText("Kept in notes")
        awaitText("Kept in this recipe's notes.")
        runBlocking {
            assertTrue(notes.notes(recipeId).any { it.chatMessageId != null && it.body == "Use garlic powder." })
        }

        // Ask for a change: the edit tools make a proposal the cook reviews.
        server.enqueue(
            jsonResponse(
                completion(
                    "",
                    listOf(
                        Triple("call-3", "add_ingredient", """{"name":"smoked paprika","quantity":"1","unit":"tsp"}"""),
                        Triple("call-4", "change_ingredient", """{"ingredient":2,"quantity":"1","unit":"kg"}"""),
                        Triple("call-5", "remove_ingredient", """{"ingredient":3}"""),
                    ),
                ),
            ),
        )
        server.enqueue(
            jsonResponse(
                completion(
                    "",
                    listOf(answerCall("call-6", """{"reply":"Smoky, bigger, and without the oil.","label":"Smoky"}""")),
                ),
            ),
        )
        compose.onNode(hasSetTextAction()).performTextInput("Make it smoky and serve six")
        compose.onNodeWithText("Ask").performClick()
        awaitText("Smoky, bigger, and without the oil.")
        awaitText("Smoky")
        compose.onNodeWithText("1 tsp smoked paprika").assertIsDisplayed()
        compose.onNodeWithText("1 kg", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Added").assertIsDisplayed()
        compose.onNodeWithContentDescription("Removed").assertIsDisplayed()
        compose.onNodeWithText("Accept").performClick()
        awaitText("Recipe changed here: Smoky")
        runBlocking {
            val saved = recipes.recipe(recipeId)
            val tomatoes = saved.ingredients.first { it.text == "tomatoes" }
            assertEquals("1", tomatoes.quantity)
            assertEquals("kg", tomatoes.unit)
            assertTrue(saved.ingredients.any { it.text == "smoked paprika" })
            assertTrue(saved.ingredients.none { it.text == "olive oil" })
        }

        // Clear asks first, then empties the thread.
        compose.onAllNodesWithText("Clear conversation").onFirst().performClick()
        awaitText("Clear this conversation? It cannot be undone.")
        compose.onAllNodesWithText("Clear conversation").onLast().performClick()
        awaitText(context.getString(R.string.chat_empty))
        runBlocking { assertTrue(chats.thread(recipeId).isEmpty()) }
    }

    @Test
    fun chatSwitchedOffExplainsAndPointsToSettings() {
        runBlocking { settings.setRecipeChatEnabled(false) }
        val offViewModel = ChatViewModel(recipeId, chat, chats, recipes, settings)
        var settingsOpened = false
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                val state by offViewModel.state.collectAsStateWithLifecycle()
                ChatPanel(
                    state = state,
                    actions = offViewModel.actions(
                        openSettings = { settingsOpened = true },
                        openUrl = {},
                        close = null,
                    ),
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        awaitText("Recipe chat is off.")
        compose.onNodeWithText(
            "Off hides the chat, and with it AI changes to saved recipes; saved conversations stay.",
        ).assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("Open Settings").performClick()
        assertTrue(settingsOpened)
    }

    private fun showPanel(onOpenUrl: (String) -> Unit) {
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                val state by viewModel.state.collectAsStateWithLifecycle()
                ChatPanel(
                    state = state,
                    actions = viewModel.actions(openSettings = {}, openUrl = onOpenUrl, close = null),
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    /** Lets Room's emissions and the background answer run, then waits for [text]. */
    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 15_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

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
}
