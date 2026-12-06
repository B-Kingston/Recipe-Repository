package com.reciperepository.app.ai.provider

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.domain.ReasoningEffort
import com.reciperepository.app.domain.SearchMode
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.ToolDefinition
import kotlinx.serialization.json.JsonObject

/** A function call the model asked for. */
data class ToolCall(val id: String, val name: String, val arguments: JsonObject)

/** One result sent back for a [ToolCall]. */
data class ToolResult(val callId: String, val content: String, val isError: Boolean = false)

/** A conversation turn the caller has already resolved. */
sealed interface ModelMessage {
    data class User(val text: String) : ModelMessage

    data class Assistant(val text: String, val toolCalls: List<ToolCall> = emptyList()) : ModelMessage

    data class ToolResults(val results: List<ToolResult>) : ModelMessage
}

/** Everything one model call needs; the model and backend live on the client. */
data class CompletionRequest(
    val systemPrompt: String,
    val messages: List<ModelMessage>,
    val tools: List<ToolDefinition> = emptyList(),
    val jsonSchema: JsonObject? = null,
    val reasoningEffort: ReasoningEffort = ReasoningEffort.Low,
    val searchMode: SearchMode = SearchMode.Off,
    /** Attach the provider's own web search beside [tools], never forcing it. */
    val hostedSearch: Boolean = false,
    val maxTokens: Int? = null,
)

data class Usage(val inputTokens: Long = 0, val outputTokens: Long = 0)

/** One model call's reply. */
data class Completion(
    val label: String,
    val text: String,
    val toolCalls: List<ToolCall> = emptyList(),
    val sources: List<Source> = emptyList(),
    val searched: Boolean = false,
    val usage: Usage = Usage(),
)

interface ModelClient {
    suspend fun complete(request: CompletionRequest): Completion
}

/** The configuration a client cannot run without (endpointAccess's checks). */
internal fun requireEndpoint(baseUrl: String, model: String) {
    if (baseUrl.isBlank()) throw AiFailure.Configuration("Missing the server URL for this AI provider.")
    if (model.isBlank()) throw AiFailure.Configuration("Choose a model for this AI provider in Settings.")
}
