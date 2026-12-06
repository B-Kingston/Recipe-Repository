package com.reciperepository.app.ai.provider

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.ApiHttp
import com.reciperepository.app.ai.ProviderPresets
import com.reciperepository.app.ai.array
import com.reciperepository.app.ai.boolean
import com.reciperepository.app.ai.httpFailure
import com.reciperepository.app.ai.long
import com.reciperepository.app.ai.obj
import com.reciperepository.app.ai.parseJsonBody
import com.reciperepository.app.ai.string
import com.reciperepository.app.domain.ReasoningEffort
import com.reciperepository.app.domain.SearchMode
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.ToolDefinition
import io.kotest.property.Arb
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProviderClientsTest {

    @Test
    fun openAiResponsesRunsAToolRoundTripWithGroundedSearch() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse(responsesFirstTurn))
            server.enqueue(jsonResponse(responsesSecondTurn))
            server.start()
            val client = OpenAiResponsesClient(
                OkHttpClient(),
                server.url("/v1").toString().trimEnd('/'),
                auth = { ResponsesAuth.ApiKey("sk-openai-key") },
                "gpt-5.6-luna",
            )
            val schema = buildJsonObject { put("type", "object") }
            val first = client.complete(
                CompletionRequest(
                    systemPrompt = "sys",
                    messages = listOf(ModelMessage.User("hi")),
                    tools = listOf(lookupTool),
                    jsonSchema = schema,
                    reasoningEffort = ReasoningEffort.Medium,
                    searchMode = SearchMode.Grounded,
                ),
            )
            assertEquals("OpenAI", first.label)
            assertEquals("", first.text)
            assertEquals("lookup", first.toolCalls.single().name)
            assertEquals("x", first.toolCalls.single().arguments.string("q"))
            assertEquals(listOf(Source("A", "https://example.com/a")), first.sources)
            assertTrue(first.searched)
            assertEquals(Usage(12, 3), first.usage)

            val firstBody = bodyOf(server)
            assertEquals("gpt-5.6-luna", firstBody.string("model"))
            assertEquals("required", firstBody.string("tool_choice"))
            assertEquals("medium", firstBody.obj("reasoning")?.string("effort"))
            assertEquals("json_schema", firstBody.obj("text")?.obj("format")?.string("type"))
            assertEquals(schema, firstBody.obj("text")?.obj("format")?.obj("schema"))
            assertEquals(
                listOf("function", "web_search"),
                firstBody.array("tools").orEmpty().filterIsInstance<JsonObject>().map { it.string("type") },
            )

            val second = client.complete(
                CompletionRequest(
                    systemPrompt = "sys",
                    messages = listOf(
                        ModelMessage.User("hi"),
                        ModelMessage.Assistant("", first.toolCalls),
                        ModelMessage.ToolResults(listOf(ToolResult("call_1", "42"))),
                    ),
                ),
            )
            assertEquals("final answer", second.text)
            assertEquals(listOf(Source("B", "https://example.com/b")), second.sources)

            val input = bodyOf(server).array("input").orEmpty().filterIsInstance<JsonObject>()
            assertEquals(
                listOf("system", "user", "function_call", "function_call_output"),
                input.map { it.string("role") ?: it.string("type") },
            )
            assertEquals("call_1", input[2].string("call_id"))
            assertEquals("42", input[3].string("output"))
        }
    }

    @Test
    fun codexSubscriptionUsesTheCodexTransportAndReadsTheStream() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                sseResponse(
                    sse(
                        """{"type":"response.web_search_call.completed"}""",
                        """{"type":"response.output_item.done","item":{"type":"message","content":[{"type":"output_text","text":"hello ","annotations":[]},{"type":"output_text","text":"world","annotations":[{"type":"url_citation","url":"https://example.com/x/","title":"X"}]}]}}""",
                        """{"type":"response.output_item.done","item":{"type":"function_call","call_id":"call_9","name":"lookup","arguments":"{\"q\":\"y\"}"}}""",
                        """{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"hello ","annotations":[]},{"type":"output_text","text":"world","annotations":[{"type":"url_citation","url":"https://example.com/x/","title":"X"}]}]},{"type":"function_call","call_id":"call_9","name":"lookup","arguments":"{\"q\":\"y\"}"}],"usage":{"input_tokens":7,"output_tokens":2}}}""",
                    ),
                ),
            )
            server.start()
            val client = OpenAiResponsesClient(
                OkHttpClient(),
                server.url("/backend-api").toString().trimEnd('/'),
                auth = { ResponsesAuth.Codex("codex-token", "acct-1") },
                "gpt-6-luna",
            )
            val completion = client.complete(
                CompletionRequest(
                    systemPrompt = "sys",
                    messages = listOf(ModelMessage.User("hi")),
                    searchMode = SearchMode.Grounded,
                ),
            )
            assertEquals("Codex", completion.label)
            assertEquals("hello world", completion.text)
            assertEquals("call_9", completion.toolCalls.single().id)
            assertEquals(listOf(Source("X", "https://example.com/x")), completion.sources)
            assertTrue(completion.searched)
            assertEquals(Usage(7, 2), completion.usage)

            val request = server.takeRequest()
            assertEquals("/backend-api/codex/responses", request.path)
            assertEquals("Bearer codex-token", request.getHeader("Authorization"))
            assertEquals("acct-1", request.getHeader("chatgpt-account-id"))
            assertEquals("responses=experimental", request.getHeader("OpenAI-Beta"))
            assertEquals("pi", request.getHeader("originator"))
            assertEquals("text/event-stream", request.getHeader("accept"))
            val body = bodyOf(request)
            assertEquals(false, body.boolean("store"))
            assertEquals(true, body.boolean("stream"))
            assertEquals("sys", body.string("instructions"))
            assertEquals(1, body.array("input")?.size)
            assertEquals("high", body.array("tools")?.filterIsInstance<JsonObject>()?.single()?.string("search_context_size"))
            assertEquals("web_search", body.obj("tool_choice")?.string("type"))
            assertEquals("auto", body.obj("reasoning")?.string("summary"))
        }
    }

    @Test
    fun anthropicMessagesRunsAToolRoundTrip() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse(anthropicToolTurn))
            server.enqueue(jsonResponse("""{"stop_reason":"end_turn","content":[{"type":"text","text":"done"}]}"""))
            server.start()
            val client = AnthropicMessagesClient(
                OkHttpClient(),
                server.url("/anthropic").toString().trimEnd('/'),
                auth = { AnthropicAuth.ApiKey("sk-ant-key") },
                "claude-sonnet-5-5",
            )
            val first = client.complete(
                CompletionRequest(
                    systemPrompt = "sys",
                    messages = listOf(ModelMessage.User("p")),
                    tools = listOf(lookupTool),
                    reasoningEffort = ReasoningEffort.Medium,
                    searchMode = SearchMode.Grounded,
                ),
            )
            assertEquals("Anthropic", first.label)
            assertEquals("Let me check.", first.text)
            assertEquals("lookup", first.toolCalls.single().name)
            assertEquals(listOf("https://example.org/c", "https://example.com/s"), first.sources.map { it.url })
            assertTrue(first.searched)
            assertEquals(Usage(10, 4), first.usage)

            val request = server.takeRequest()
            assertEquals("/anthropic/v1/messages", request.path)
            assertEquals("sk-ant-key", request.getHeader("x-api-key"))
            assertEquals("2023-06-01", request.getHeader("anthropic-version"))
            val body = bodyOf(request)
            val system = body.array("system").orEmpty().filterIsInstance<JsonObject>()
            assertEquals("sys", system.single().string("text"))
            assertEquals("ephemeral", system.single().obj("cache_control")?.string("type"))
            assertEquals("adaptive", body.obj("thinking")?.string("type"))
            assertEquals("medium", body.obj("output_config")?.string("effort"))
            assertEquals(
                listOf("lookup", "web_search"),
                body.array("tools").orEmpty().filterIsInstance<JsonObject>().map { it.string("name") },
            )

            val second = client.complete(
                CompletionRequest(
                    systemPrompt = "sys",
                    messages = listOf(
                        ModelMessage.User("p"),
                        ModelMessage.Assistant("Let me check.", first.toolCalls),
                        ModelMessage.ToolResults(listOf(ToolResult("toolu_1", "done", isError = true))),
                    ),
                ),
            )
            assertEquals("done", second.text)
            val messages = bodyOf(server).array("messages").orEmpty().filterIsInstance<JsonObject>()
            val blocks = messages.last().array("content").orEmpty().filterIsInstance<JsonObject>()
            assertEquals("tool_result", blocks.single().string("type"))
            assertEquals("toolu_1", blocks.single().string("tool_use_id"))
            assertEquals(true, blocks.single().boolean("is_error"))
        }
    }

    @Test
    fun anthropicOAuthSendsTheClaudeCodeIdentityAndBetas() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse("""{"stop_reason":"end_turn","content":[{"type":"text","text":"ok"}]}"""))
            server.start()
            val client = AnthropicMessagesClient(
                OkHttpClient(),
                server.url("/").toString().trimEnd('/'),
                auth = { AnthropicAuth.OAuth("sk-ant-oat-token") },
                "claude-opus-4-5",
            )
            assertEquals(
                "ok",
                client.complete(
                    CompletionRequest(
                        systemPrompt = "sys",
                        messages = listOf(ModelMessage.User("p")),
                        reasoningEffort = ReasoningEffort.Medium,
                    ),
                ).text,
            )
            val request = server.takeRequest()
            assertEquals("Bearer sk-ant-oat-token", request.getHeader("Authorization"))
            assertTrue(request.getHeader("anthropic-beta").orEmpty().contains("claude-code-20250219"))
            assertTrue(request.getHeader("anthropic-beta").orEmpty().contains("oauth-2025-04-20"))
            assertTrue(request.getHeader("anthropic-beta").orEmpty().contains("interleaved-thinking-2025-05-14"))
            assertEquals("cli", request.getHeader("x-app"))
            assertEquals("claude-cli/2.1.280", request.getHeader("User-Agent"))
            val body = bodyOf(request)
            val system = body.array("system").orEmpty().filterIsInstance<JsonObject>()
            assertEquals(2, system.size)
            assertEquals("You are Claude Code, Anthropic's official CLI for Claude.", system[0].string("text"))
            assertEquals("sys", system[1].string("text"))
            assertEquals("enabled", body.obj("thinking")?.string("type"))
            assertEquals(4096L, body.obj("thinking")?.long("budget_tokens"))
            assertEquals(4096L + 8192L, body.long("max_tokens"))

            assertEquals("max", anthropicThinking("claude-sonnet-4-6", ReasoningEffort.XHigh).outputConfig?.string("effort"))
            assertEquals("xhigh", anthropicThinking("claude-opus-5-5", ReasoningEffort.XHigh).outputConfig?.string("effort"))
            assertEquals(1024L, anthropicThinking("claude-haiku-4-5", ReasoningEffort.Low).thinking.long("budget_tokens"))
            assertNull(claudeGeneration("my-proxy-alias"))
        }
    }

    @Test
    fun anthropicContinuesAPausedSearchTurn() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                jsonResponse(
                    """{"stop_reason":"pause_turn","content":[{"type":"server_tool_use","id":"s1","name":"web_search","input":{}}]}""",
                ),
            )
            server.enqueue(jsonResponse("""{"stop_reason":"end_turn","content":[{"type":"text","text":"done"}]}"""))
            server.start()
            val client = AnthropicMessagesClient(
                OkHttpClient(),
                server.url("/").toString().trimEnd('/'),
                auth = { AnthropicAuth.ApiKey("k") },
                "claude-sonnet-5-5",
            )
            val completion = client.complete(
                CompletionRequest(
                    systemPrompt = "s",
                    messages = listOf(ModelMessage.User("p")),
                    searchMode = SearchMode.Grounded,
                ),
            )
            assertEquals("done", completion.text)
            server.takeRequest()
            val messages = bodyOf(server).array("messages").orEmpty().filterIsInstance<JsonObject>()
            assertEquals(listOf("user", "assistant"), messages.map { it.string("role") })
            assertEquals("server_tool_use", messages[1].array("content").orEmpty().filterIsInstance<JsonObject>().single().string("type"))
        }
    }

    @Test
    fun compatibleClientPostsChatCompletionsAndReplaysToolResults() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse(chatToolTurn))
            server.enqueue(jsonResponse("""{"choices":[{"finish_reason":"stop","message":{"content":"done"}}]}"""))
            server.start()
            val client = OpenAiCompatibleClient(
                OkHttpClient(),
                server.url("/compat").toString().trimEnd('/'),
                apiKey = null,
                model = "llama3",
                label = "llama.cpp",
            )
            val first = client.complete(
                CompletionRequest(
                    systemPrompt = "sys",
                    messages = listOf(ModelMessage.User("p")),
                    tools = listOf(lookupTool),
                    jsonSchema = buildJsonObject { put("type", "object") },
                    maxTokens = 42,
                ),
            )
            assertEquals("llama.cpp", first.label)
            assertEquals("lookup", first.toolCalls.single().name)
            assertEquals(Usage(4, 2), first.usage)

            val request = server.takeRequest()
            assertEquals("/compat/chat/completions", request.path)
            assertNull(request.getHeader("Authorization"))
            val body = bodyOf(request)
            assertEquals("llama3", body.string("model"))
            assertEquals("json_schema", body.obj("response_format")?.string("type"))
            assertEquals(42L, body.long("max_tokens"))
            assertEquals("lookup", body.array("tools").orEmpty().filterIsInstance<JsonObject>().single().obj("function")?.string("name"))
            assertEquals("system", body.array("messages").orEmpty().filterIsInstance<JsonObject>().first().string("role"))

            assertEquals(
                "done",
                client.complete(
                    CompletionRequest(
                        systemPrompt = "sys",
                        messages = listOf(
                            ModelMessage.User("p"),
                            ModelMessage.Assistant("", first.toolCalls),
                            ModelMessage.ToolResults(listOf(ToolResult("call_1", "42"))),
                        ),
                    ),
                ).text,
            )
            val toolMessage = bodyOf(server).array("messages").orEmpty().filterIsInstance<JsonObject>().last()
            assertEquals("tool", toolMessage.string("role"))
            assertEquals("call_1", toolMessage.string("tool_call_id"))
        }
    }

    @Test
    fun httpFailuresFollowTheWorkerAuthContract() {
        val key = "sk-secret-key-1"
        val padding = "x".repeat(400)
        val cases = listOf(
            FailureCase(401, "", "401", auth = true),
            FailureCase(400, """{"error":{"message":"API key not valid"}}""", "Gemini", auth = true),
            FailureCase(400, """{"error":"Incorrect API key provided"}""", "xAI", auth = true),
            FailureCase(400, "$padding invalid_grant", "wording after the cut", auth = true),
            FailureCase(403, """{"error":{"code":"unsupported_country_region_territory"}}""", "region block"),
            FailureCase(400, """{"error":"bad request"}""", "plain 400"),
            FailureCase(429, "", "429", retryable = true),
        )
        for (case in cases) {
            val failure = httpFailure(case.status, case.body, key)
            val label = "${case.label} (HTTP ${case.status})"
            when {
                case.auth -> assertTrue("$label was ${failure::class.simpleName}", failure is AiFailure.Auth)
                case.retryable ->
                    assertTrue("$label was not a retryable Worker", failure is AiFailure.Worker && failure.retryable)
                else -> assertTrue("$label was not a final Worker", failure is AiFailure.Worker && !failure.retryable)
            }
            assertFalse("$label leaked the key", failure.message.orEmpty().contains(key))
        }
    }

    @Test
    fun sseFailureEventsMapTokenExpiryAndAccountLimits() {
        val auth = assertThrows(AiFailure.Auth::class.java) {
            parseResponsesSse(sse("""{"type":"error","code":"token_expired"}"""), "Codex")
        }
        assertFalse(auth.retryable)

        val limited = assertThrows(AiFailure.Worker::class.java) {
            parseResponsesSse(
                sse("""{"type":"error","code":"usage_limit_reached","message":"try later"}"""),
                "Codex",
            )
        }
        assertFalse(limited.retryable)

        val retried = assertThrows(AiFailure.Worker::class.java) {
            parseResponsesSse(sse("""{"type":"error","code":"server_error","message":"boom"}"""), "Codex")
        }
        assertTrue(retried.retryable)
    }

    private data class FailureCase(
        val status: Int,
        val body: String,
        val label: String,
        val auth: Boolean = false,
        val retryable: Boolean = false,
    )

    @Test
    fun modelDiscoveryFollowsEachBackend() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val catalog = ModelCatalog(OkHttpClient())

            server.enqueue(
                jsonResponse(
                    """{"data":[{"id":"old","created":1},{"id":"new","created":3},{"id":"mid","created":2},{"id":"new","created":3}]}""",
                ),
            )
            assertEquals(
                listOf("new", "mid", "old"),
                catalog.listEndpointModels("openai", server.url("/v1").toString().trimEnd('/'), "sk"),
            )
            assertEquals("Bearer sk", server.takeRequest().getHeader("Authorization"))

            server.enqueue(
                jsonResponse("""{"data":[{"id":"claude-opus-5-5"},{"id":"claude-sonnet-5-5"}],"has_more":true,"last_id":"claude-sonnet-5-5"}"""),
            )
            server.enqueue(jsonResponse("""{"data":[{"id":"claude-haiku-4-5"}],"has_more":false}"""))
            assertEquals(
                listOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-4-5"),
                catalog.listEndpointModels("anthropic", server.url("/anthropic").toString().trimEnd('/'), "k"),
            )
            assertEquals(
                "/anthropic/v1/models?limit=1000",
                server.takeRequest().path,
            )
            assertEquals(
                "/anthropic/v1/models?limit=1000&after_id=claude-sonnet-5-5",
                server.takeRequest().path,
            )

            server.enqueue(jsonResponse("""{"data":[{"id":"llama3","created":1}]}"""))
            assertEquals(
                listOf("llama3"),
                catalog.listEndpointModels("openai-compatible", server.url("/ollama/v1").toString().trimEnd('/')),
            )
            assertNull(server.takeRequest().getHeader("Authorization"))

            assertEquals(
                listOf("gpt-6.1-sol", "gpt-6-sol", "gpt-6-luna", "gpt-6-astra", "gpt-5.6-terra", "gpt-5.6-sol", "gpt-5.6-luna", "gpt-5.5", "gpt-5.3-codex-spark"),
                catalog.subscriptionModels("openai-codex"),
            )

            assertTrue(ProviderPresets.endpointHasWebSearch("openai", "https://api.openai.com/v1/"))
            assertTrue(ProviderPresets.endpointHasWebSearch("anthropic", "https://api.anthropic.com"))
            assertFalse(ProviderPresets.endpointHasWebSearch("openai", "https://proxy.example.com/v1"))
            assertFalse(ProviderPresets.endpointHasWebSearch("google", "https://generativelanguage.googleapis.com/v1beta/openai"))
            assertFalse(ProviderPresets.endpointHasWebSearch("openai-compatible", "https://api.openai.com/v1"))
        }
    }

    @Test
    fun catalogModelIdsSortsNumericallyNewestFirst() {
        assertEquals(
            listOf("gpt-5.6-terra", "gpt-5.6-sol", "gpt-5.6-luna", "gpt-5.5", "gpt-5.4-mini", "gpt-5.4", "gpt-5.3-codex-spark"),
            catalogModelIds(
                listOf("gpt-5.4", "gpt-5.6-sol", "gpt-5.3-codex-spark", "gpt-5.6-terra", "gpt-5.5", "gpt-5.4-mini", "gpt-5.6-luna"),
            ),
        )
        assertEquals(
            listOf("gpt-5.10", "gpt-5.9", "claude-sonnet-5-10", "claude-sonnet-5-9"),
            catalogModelIds(listOf("gpt-5.9", "gpt-5.10", "claude-sonnet-5-9", "claude-sonnet-5-10")),
        )
        assertEquals(
            listOf("gpt-5.6-sol", "gpt-5.4-mini"),
            catalogModelIds(listOf("gpt-5.6-sol", "gpt-5.6-sol", "", "  ", "gpt-5.4-mini")),
        )
    }

    @Test
    fun responseParsersFailOnlyAsOutput() = runBlocking {
        val parsers: List<(JsonElement) -> Unit> = listOf(
            { parseResponsesOutput(it) },
            { parseAnthropicOutput(it) },
            { parseChatCompletion(it) },
        )
        for (weird in listOf("null", "[]", "42", "\"text\"")) {
            val element = Json.parseToJsonElement(weird)
            for (parser in parsers) {
                try {
                    parser(element)
                    fail("$parser accepted $weird")
                } catch (e: AiFailure.Output) {
                    // The only failure a malformed reply may produce.
                }
            }
        }
        checkAll(Arb.string(0..500)) { text ->
            val decoded = try {
                parseJsonBody(text)
            } catch (e: AiFailure.Output) {
                null
            }
            if (decoded != null) {
                for (parser in parsers) {
                    try {
                        parser(decoded)
                    } catch (e: AiFailure.Output) {
                        // Expected: arbitrary JSON is not a provider reply.
                    } catch (e: Throwable) {
                        fail("$parser threw ${e::class.simpleName} for $text")
                    }
                }
            }
            try {
                parseResponsesSse(text, "Codex")
            } catch (e: AiFailure) {
                // Expected: a stream event may be a provider failure.
            } catch (e: Throwable) {
                fail("parseResponsesSse threw ${e::class.simpleName} for $text")
            }
        }
        Unit
    }

    private fun bodyOf(server: MockWebServer): JsonObject = bodyOf(server.takeRequest())

    private fun bodyOf(request: RecordedRequest): JsonObject =
        checkNotNull(Json.parseToJsonElement(request.body.readUtf8()) as? JsonObject)

    private fun jsonResponse(body: String, status: Int = 200): MockResponse = MockResponse()
        .setResponseCode(status)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private fun sseResponse(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "text/event-stream")
        .setBody(body)

    private fun sse(vararg events: String): String = events.joinToString("") { "data: $it\n\n" }

    private val lookupTool = ToolDefinition(
        name = "lookup",
        description = "Look something up.",
        parameters = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("q", buildJsonObject { put("type", "string") }) })
            put("required", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("q"))))
        },
    )

    private val responsesFirstTurn = """
        {"status":"completed","output":[
          {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[{"url":"https://example.com/a/","title":"A"}]}},
          {"type":"function_call","call_id":"call_1","name":"lookup","arguments":"{\"q\":\"x\"}"}
        ],"usage":{"input_tokens":12,"output_tokens":3}}
    """.trimIndent()

    private val responsesSecondTurn = """
        {"status":"completed","output":[
          {"type":"message","content":[{"type":"output_text","text":"final answer","annotations":[{"type":"url_citation","url":"https://example.com/b","title":"B"}]}]}
        ],"usage":{"input_tokens":2,"output_tokens":9}}
    """.trimIndent()

    private val anthropicToolTurn = """
        {"stop_reason":"tool_use","content":[
          {"type":"text","text":"Let me check.","citations":[{"type":"web_search_result_location","url":"https://example.org/c","title":"C"}]},
          {"type":"tool_use","id":"toolu_1","name":"lookup","input":{"q":"x"}},
          {"type":"web_search_tool_result","content":[{"type":"web_search_result","url":"https://example.com/s/","title":"S"}]}
        ],"usage":{"input_tokens":10,"output_tokens":4}}
    """.trimIndent()

    private val chatToolTurn = """
        {"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"tool_calls":[
          {"id":"call_1","type":"function","function":{"name":"lookup","arguments":"{\"q\":\"x\"}"}}
        ]}}],"usage":{"prompt_tokens":4,"completion_tokens":2}}
    """.trimIndent()
}
