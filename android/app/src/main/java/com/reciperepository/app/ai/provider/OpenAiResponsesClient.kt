package com.reciperepository.app.ai.provider

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.ApiHttp
import com.reciperepository.app.ai.obj
import com.reciperepository.app.ai.search.webSearchTool
import com.reciperepository.app.ai.string
import com.reciperepository.app.domain.SearchMode
import com.reciperepository.app.domain.ToolDefinition
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/** The login an OpenAI Responses call runs with. */
sealed interface ResponsesAuth {
    data class ApiKey(val key: String) : ResponsesAuth

    data class Codex(val accessToken: String, val accountId: String) : ResponsesAuth
}

/** The Codex backend's base URL; the client appends `/codex/responses`. */
const val CODEX_BASE_URL = "https://chatgpt.com/backend-api"

/**
 * The Responses API: a plain API key at [baseUrl], or a ChatGPT subscription
 * through the Codex backend. The Codex path mirrors pi-ai's
 * openai-codex-responses transport: the /codex/responses path, SSE, the
 * account header, and store false.
 */
class OpenAiResponsesClient(
    http: OkHttpClient,
    private val baseUrl: String,
    private val auth: suspend () -> ResponsesAuth,
    private val model: String,
) : ModelClient {

    private val api = ApiHttp(http)

    override suspend fun complete(request: CompletionRequest): Completion {
        requireEndpoint(baseUrl, model)
        val current = auth()
        if (current is ResponsesAuth.ApiKey && current.key.isBlank()) {
            throw AiFailure.Configuration("Missing API key for this AI provider.")
        }
        val label = if (current is ResponsesAuth.Codex) "Codex" else "OpenAI"
        val reply = when (current) {
            is ResponsesAuth.ApiKey -> completeWithKey(request, current.key)
            is ResponsesAuth.Codex -> completeViaCodex(request, current, label)
        }
        if (reply.refused) throw AiFailure.Worker("$label refused the request.")
        return reply.toCompletion(label)
    }

    private suspend fun completeWithKey(request: CompletionRequest, key: String): ParsedReply {
        val data = api.postJson(url(), jsonHeaders(key), requestBody(request, codex = false), secret = key)
        val root = data as? JsonObject ?: throw AiFailure.Output("The AI provider returned an invalid response.")
        val status = root.string("status")
        if (status != null && status != "completed") {
            val reason = root.obj("incomplete_details")?.string("reason") ?: "unknown reason"
            throw AiFailure.Worker("OpenAI response incomplete: $reason")
        }
        return parseResponsesOutput(root)
    }

    private suspend fun completeViaCodex(
        request: CompletionRequest,
        codex: ResponsesAuth.Codex,
        label: String,
    ): ParsedReply {
        val text = api.postForText(
            codexUrl(),
            codexHeaders(codex),
            requestBody(request, codex = true),
            secret = codex.accessToken,
        )
        return parseResponsesSse(text, label)
    }

    private fun requestBody(request: CompletionRequest, codex: Boolean): JsonObject {
        val tools = request.tools.map(::functionTool).toMutableList()
        var toolChoice: JsonElement? = when {
            codex -> JsonPrimitive("auto")
            tools.isEmpty() -> null
            else -> JsonPrimitive("auto")
        }
        when {
            request.searchMode != SearchMode.Off -> {
                tools += webSearchTool(if (codex) "high" else null)
                toolChoice = when {
                    request.searchMode != SearchMode.Grounded -> JsonPrimitive("auto")
                    codex -> buildJsonObject { put("type", "web_search") }
                    else -> JsonPrimitive("required")
                }
            }

            request.hostedSearch -> tools += webSearchTool("medium")
        }
        return buildJsonObject {
            put("model", model)
            if (codex) {
                put("store", false)
                put("stream", true)
                put("instructions", request.systemPrompt.ifEmpty { "You are a helpful assistant." })
                put("include", buildJsonArray { add(JsonPrimitive("reasoning.encrypted_content")) })
                put("parallel_tool_calls", true)
            }
            put("input", inputItems(request, codex))
            put("reasoning", reasoningOf(request, summary = codex))
            put("text", outputFormat(request))
            if (tools.isNotEmpty()) put("tools", buildJsonArray { tools.forEach(::add) })
            toolChoice?.let { put("tool_choice", it) }
            request.maxTokens?.let { put("max_output_tokens", it) }
        }
    }

    private fun inputItems(request: CompletionRequest, codex: Boolean): JsonArray = buildJsonArray {
        if (!codex && request.systemPrompt.isNotEmpty()) {
            add(buildJsonObject {
                put("role", "system")
                put("content", request.systemPrompt)
            })
        }
        for (message in request.messages) {
            when (message) {
                is ModelMessage.User -> add(buildJsonObject {
                    put("role", "user")
                    put("content", message.text)
                })

                is ModelMessage.Assistant -> {
                    if (message.text.isNotEmpty()) add(buildJsonObject {
                        put("role", "assistant")
                        put("content", message.text)
                    })
                    for (call in message.toolCalls) add(buildJsonObject {
                        put("type", "function_call")
                        put("call_id", call.id)
                        put("name", call.name)
                        put("arguments", call.arguments.toString())
                    })
                }

                is ModelMessage.ToolResults -> for (result in message.results) add(buildJsonObject {
                    put("type", "function_call_output")
                    put("call_id", result.callId)
                    put("output", result.content)
                })
            }
        }
    }

    private fun reasoningOf(request: CompletionRequest, summary: Boolean): JsonObject = buildJsonObject {
        put("effort", request.reasoningEffort.wire)
        if (summary) put("summary", "auto")
    }

    private fun outputFormat(request: CompletionRequest): JsonObject = buildJsonObject {
        put("verbosity", "low")
        request.jsonSchema?.let { schema ->
            put("format", buildJsonObject {
                put("type", "json_schema")
                put("name", "reply")
                put("schema", schema)
            })
        }
    }

    private fun functionTool(tool: ToolDefinition): JsonObject = buildJsonObject {
        put("type", "function")
        put("name", tool.name)
        put("description", tool.description)
        put("parameters", tool.parameters)
    }

    private fun jsonHeaders(key: String): Map<String, String> = mapOf(
        "Authorization" to "Bearer $key",
        "Content-Type" to "application/json",
    )

    private fun codexHeaders(codex: ResponsesAuth.Codex): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${codex.accessToken}",
        "chatgpt-account-id" to codex.accountId,
        "OpenAI-Beta" to "responses=experimental",
        "originator" to "pi",
        "User-Agent" to "pi (android)",
        "accept" to "text/event-stream",
        "content-type" to "application/json",
    )

    private fun url(): String = "${baseUrl.trimEnd('/')}/responses"

    private fun codexUrl(): String {
        val base = baseUrl.trimEnd('/')
        return when {
            base.endsWith("/codex/responses") -> base
            base.endsWith("/codex") -> "$base/responses"
            else -> "$base/codex/responses"
        }
    }
}
