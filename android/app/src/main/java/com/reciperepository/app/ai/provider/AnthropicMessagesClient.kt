package com.reciperepository.app.ai.provider

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.ApiHttp
import com.reciperepository.app.ai.MODEL_TIMEOUT_MS
import com.reciperepository.app.ai.array
import com.reciperepository.app.ai.obj
import com.reciperepository.app.ai.string
import com.reciperepository.app.domain.SearchMode
import com.reciperepository.app.domain.ToolDefinition
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/** The login a Messages API call runs with. */
sealed interface AnthropicAuth {
    data class ApiKey(val key: String) : AnthropicAuth

    data class OAuth(val accessToken: String) : AnthropicAuth
}

/**
 * The Anthropic Messages API, with an API key or a Claude subscription's OAuth
 * bearer. The OAuth path mirrors pi-ai's anthropic transport: the Claude Code
 * identity prompt and headers, and the claude-code/oauth betas.
 */
class AnthropicMessagesClient(
    http: OkHttpClient,
    private val baseUrl: String,
    private val auth: suspend () -> AnthropicAuth,
    private val model: String,
) : ModelClient {

    private val api = ApiHttp(http)

    override suspend fun complete(request: CompletionRequest): Completion {
        requireEndpoint(baseUrl, model)
        val thinking = anthropicThinking(model, request.reasoningEffort)
        val messages = request.messages.map(::messageOf).toMutableList()
        val turnContent = mutableListOf<JsonObject>()
        val deadline = System.currentTimeMillis() + MODEL_TIMEOUT_MS
        var label = "Anthropic"
        var continuations = 0
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) {
                throw AiFailure.Worker("Anthropic web search did not finish its turn in time.")
            }
            val current = auth()
            label = if (current is AnthropicAuth.OAuth) "Claude" else "Anthropic"
            if (current is AnthropicAuth.ApiKey && current.key.isBlank()) {
                throw AiFailure.Configuration("Missing API key for this AI provider.")
            }
            val data = api.postJson(
                anthropicUrl(baseUrl),
                headers(current, thinking),
                requestBody(request, current, thinking, JsonArray(messages)),
                secret = secret(current),
                timeoutMs = remaining,
            )
            val root = data as? JsonObject ?: throw AiFailure.Output("The AI provider returned an invalid response.")
            val content = root.array("content").orEmpty().filterIsInstance<JsonObject>()
            turnContent += content
            val stop = root.string("stop_reason")
            if (stop != "pause_turn") {
                if (stop == "max_tokens") {
                    val message = if (label == "Claude") {
                        "Claude response was truncated by its output limit."
                    } else {
                        "Anthropic response was truncated by max_tokens."
                    }
                    throw AiFailure.Worker(message)
                }
                val reply = parseAnthropicOutput(JsonObject(root + ("content" to JsonArray(turnContent))))
                if (reply.refused) throw AiFailure.Worker("$label refused the request.")
                return reply.toCompletion(label)
            }
            if (continuations == ANTHROPIC_MAX_CONTINUATIONS) {
                throw AiFailure.Worker("Anthropic web search did not finish its turn.", retryable = true)
            }
            continuations += 1
            appendContinuation(messages, content)
        }
    }

    private fun requestBody(
        request: CompletionRequest,
        auth: AnthropicAuth,
        thinking: AnthropicThinking,
        messages: JsonArray,
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("max_tokens", request.maxTokens ?: thinking.maxTokens)
        put("thinking", thinking.thinking)
        thinking.outputConfig?.let { put("output_config", it) }
        val system = systemBlocks(auth, request.systemPrompt)
        if (system.isNotEmpty()) put("system", buildJsonArray { system.forEach(::add) })
        put("messages", messages)
        val tools = request.tools.map(::toolOf).toMutableList()
        when {
            request.searchMode != SearchMode.Off ->
                tools += searchTool(maxUses = if (auth is AnthropicAuth.OAuth) GENERATION_HOSTED_SEARCHES else null)

            request.hostedSearch -> tools += searchTool(CHAT_HOSTED_SEARCHES)
        }
        if (tools.isNotEmpty()) put("tools", buildJsonArray { tools.forEach(::add) })
        // Anthropic has no structured-output parameter: the prompt carries the
        // schema, as it does for the server's native and subscription paths.
    }

    private fun systemBlocks(auth: AnthropicAuth, prompt: String): List<JsonObject> {
        val blocks = mutableListOf<JsonObject>()
        if (auth is AnthropicAuth.OAuth) blocks += textBlock(CLAUDE_CODE_IDENTITY)
        if (prompt.isNotEmpty()) blocks += textBlock(prompt)
        return blocks
    }

    private fun textBlock(text: String): JsonObject = buildJsonObject {
        put("type", "text")
        put("text", text)
        put("cache_control", buildJsonObject { put("type", "ephemeral") })
    }

    private fun messageOf(message: ModelMessage): JsonObject = buildJsonObject {
        when (message) {
            is ModelMessage.User -> {
                put("role", "user")
                put("content", message.text)
            }

            is ModelMessage.Assistant -> {
                put("role", "assistant")
                put("content", buildJsonArray {
                    if (message.text.isNotEmpty()) add(buildJsonObject {
                        put("type", "text")
                        put("text", message.text)
                    })
                    for (call in message.toolCalls) add(buildJsonObject {
                        put("type", "tool_use")
                        put("id", call.id)
                        put("name", call.name)
                        put("input", call.arguments)
                    })
                })
            }

            is ModelMessage.ToolResults -> {
                put("role", "user")
                put("content", buildJsonArray {
                    for (result in message.results) add(buildJsonObject {
                        put("type", "tool_result")
                        put("tool_use_id", result.callId)
                        put("content", result.content)
                        if (result.isError) put("is_error", true)
                    })
                })
            }
        }
    }

    private fun toolOf(tool: ToolDefinition): JsonObject = buildJsonObject {
        put("name", tool.name)
        put("description", tool.description)
        put("input_schema", tool.parameters)
    }

    private fun searchTool(maxUses: Int?): JsonObject = buildJsonObject {
        put("type", "web_search_20250305")
        put("name", "web_search")
        if (maxUses != null) put("max_uses", maxUses)
    }

    /** A paused turn is continued by sending the paused assistant content back unchanged. */
    private fun appendContinuation(messages: MutableList<JsonObject>, content: List<JsonObject>) {
        val last = messages.lastOrNull()
        if (last?.string("role") == "assistant") {
            val existing = last.array("content").orEmpty()
            messages[messages.lastIndex] = JsonObject(last + ("content" to JsonArray(existing + content)))
        } else {
            messages += buildJsonObject {
                put("role", "assistant")
                put("content", JsonArray(content))
            }
        }
    }

    private fun headers(auth: AnthropicAuth, thinking: AnthropicThinking): Map<String, String> = when (auth) {
        is AnthropicAuth.ApiKey -> mapOf(
            "x-api-key" to auth.key,
            "anthropic-version" to ANTHROPIC_VERSION,
            "Content-Type" to "application/json",
        )

        is AnthropicAuth.OAuth -> {
            val betas = mutableListOf("claude-code-20250219", "oauth-2025-04-20")
            if (thinking.thinking.string("type") == "enabled") {
                betas += "interleaved-thinking-2025-05-14"
            }
            mapOf(
                "Authorization" to "Bearer ${auth.accessToken}",
                "anthropic-version" to ANTHROPIC_VERSION,
                "anthropic-beta" to betas.joinToString(","),
                "anthropic-dangerous-direct-browser-access" to "true",
                "x-app" to "cli",
                "User-Agent" to "claude-cli/$CLAUDE_CODE_VERSION",
                "accept" to "application/json",
                "Content-Type" to "application/json",
            )
        }
    }

    private fun secret(auth: AnthropicAuth): String = when (auth) {
        is AnthropicAuth.ApiKey -> auth.key
        is AnthropicAuth.OAuth -> auth.accessToken
    }

    private companion object {
        const val ANTHROPIC_VERSION = "2023-06-01"
        const val CLAUDE_CODE_VERSION = "2.1.280"
        const val CLAUDE_CODE_IDENTITY = "You are Claude Code, Anthropic's official CLI for Claude."

        /** Searches generation's server tool may run in one request. */
        const val GENERATION_HOSTED_SEARCHES = 5

        /** Searches one chat lookup may run, well under the server's loop limit. */
        const val CHAT_HOSTED_SEARCHES = 4

        /** A paused long search turn is continued at most this many times. */
        const val ANTHROPIC_MAX_CONTINUATIONS = 5
    }
}

/** A Messages API URL: append /v1/<path>, unless the base already ends in /v1. */
internal fun anthropicUrl(baseUrl: String, path: String = "messages"): String {
    val base = baseUrl.trimEnd('/')
    return if (base.endsWith("/v1", ignoreCase = true)) "$base/$path" else "$base/v1/$path"
}
