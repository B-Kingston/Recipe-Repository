package com.reciperepository.app.ai.provider

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.ApiHttp
import com.reciperepository.app.ai.array
import com.reciperepository.app.ai.string
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/**
 * Any server that speaks OpenAI Chat Completions: a custom Ollama/llama.cpp or
 * vLLM server, or a pi-ai provider's compatible endpoint. The request stays
 * conservative on purpose: no developer role, reasoning_effort, or store, all
 * of which many such servers reject (piAiModel's custom-server shape).
 */
class OpenAiCompatibleClient(
    http: OkHttpClient,
    private val baseUrl: String,
    private val apiKey: String?,
    private val model: String,
    private val label: String = "OpenAI-compatible",
) : ModelClient {

    private val api = ApiHttp(http)

    override suspend fun complete(request: CompletionRequest): Completion {
        requireEndpoint(baseUrl, model)
        val data = api.postJson(
            "${baseUrl.trimEnd('/')}/chat/completions",
            headers(),
            requestBody(request),
            secret = apiKey.orEmpty(),
        )
        val root = data as? JsonObject ?: throw AiFailure.Output("The AI provider returned an invalid response.")
        val finish = ((root.array("choices")?.firstOrNull() as? JsonObject)?.string("finish_reason"))
        if (finish == "length") throw AiFailure.Worker("$label response was truncated by its output limit.")
        if (finish == "content_filter") throw AiFailure.Worker("$label refused the request.")
        if (finish != null && finish !in setOf("stop", "tool_calls", "function_call")) {
            throw AiFailure.Worker("$label response stopped: $finish")
        }
        val reply = parseChatCompletion(root)
        if (reply.refused) throw AiFailure.Worker("$label refused the request.")
        return reply.toCompletion(label)
    }

    private fun requestBody(request: CompletionRequest): JsonObject = buildJsonObject {
        put("model", model)
        put("messages", buildJsonArray {
            if (request.systemPrompt.isNotEmpty()) add(buildJsonObject {
                put("role", "system")
                put("content", request.systemPrompt)
            })
            for (message in request.messages) {
                when (message) {
                    is ModelMessage.User -> add(buildJsonObject {
                        put("role", "user")
                        put("content", message.text)
                    })

                    is ModelMessage.Assistant -> add(buildJsonObject {
                        put("role", "assistant")
                        put("content", message.text)
                        if (message.toolCalls.isNotEmpty()) put("tool_calls", buildJsonArray {
                            message.toolCalls.forEach { call ->
                                add(buildJsonObject {
                                    put("id", call.id)
                                    put("type", "function")
                                    put("function", buildJsonObject {
                                        put("name", call.name)
                                        put("arguments", call.arguments.toString())
                                    })
                                })
                            }
                        })
                    })

                    is ModelMessage.ToolResults -> for (result in message.results) add(buildJsonObject {
                        put("role", "tool")
                        put("tool_call_id", result.callId)
                        put("content", result.content)
                    })
                }
            }
        })
        if (request.tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                request.tools.forEach { tool ->
                    add(buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("parameters", tool.parameters)
                        })
                    })
                }
            })
            put("tool_choice", JsonPrimitive("auto"))
        }
        request.jsonSchema?.let { schema ->
            put("response_format", buildJsonObject {
                put("type", "json_schema")
                put("json_schema", buildJsonObject {
                    put("name", "reply")
                    put("schema", schema)
                })
            })
        }
        request.maxTokens?.let { put("max_tokens", it) }
    }

    private fun headers(): Map<String, String> = buildMap {
        put("Content-Type", "application/json")
        if (!apiKey.isNullOrBlank()) put("Authorization", "Bearer $apiKey")
    }
}
