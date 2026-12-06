package com.reciperepository.app.ai.provider

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.array
import com.reciperepository.app.ai.isAuthFailureText
import com.reciperepository.app.ai.obj
import com.reciperepository.app.ai.search.SourceCollector
import com.reciperepository.app.ai.string
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Reduces a Codex Responses SSE stream to what the worker needs. Event types
 * follow the Responses API stream (pi-ai's mapCodexEvents); an event body that
 * is not a JSON object is ignored, as the provider may add diagnostics.
 *
 * The terminal response's output list is authoritative, so an item that also
 * arrived as `response.output_item.done` is not counted twice.
 */
internal fun parseResponsesSse(text: String, label: String): ParsedReply {
    val stream = ResponsesStream()
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    for (block in normalized.split("\n\n")) {
        val data = block.lineSequence()
            .filter { it.startsWith("data:") }
            .joinToString("\n") { it.removePrefix("data:").trim() }
            .trim()
        if (data.isEmpty() || data == "[DONE]") continue
        val event = runCatching { Json.parseToJsonElement(data) }.getOrNull() as? JsonObject ?: continue
        stream.event(event)
    }
    return stream.reply(label)
}

private class ResponsesStream {
    private val collector = SourceCollector()
    private val doneItems = mutableListOf<JsonObject>()
    private val deltas = StringBuilder()
    private var finalItems: List<JsonObject> = emptyList()
    private var usage = Usage()
    private var refused = false
    private var terminal = false
    private var failure: String? = null
    private var incomplete: String? = null

    fun event(event: JsonObject) {
        when (event.string("type")) {
            "error" -> failure = failureText(event, "Codex request failed.")

            "response.failed" -> {
                val response = event.obj("response")
                failure = response?.obj("error")?.let { failureText(it, "Codex response failed.") }
                    ?: "Codex response failed."
            }

            "response.completed", "response.done", "response.incomplete" -> {
                val response = event.obj("response") ?: return
                terminal = true
                finalItems = response.array("output").orEmpty().filterIsInstance<JsonObject>()
                usage = usageOf(response, "input_tokens", "output_tokens")
                if (response.string("status") == "incomplete") {
                    incomplete = response.obj("incomplete_details")?.string("reason") ?: "unknown reason"
                }
            }

            "response.output_item.done" -> event.obj("item")?.let(doneItems::add)

            "response.output_text.delta" -> deltas.append(event.string("delta").orEmpty())

            "response.refusal.delta" -> refused = true

            "response.web_search_call.completed" -> collector.markInvoked()

            "response.output_text.annotation.added" ->
                event.obj("annotation")?.let { annotation ->
                    if (annotation.string("type") == "url_citation") collector.add(annotation)
                }
        }
    }

    fun reply(label: String): ParsedReply {
        failure?.let {
            throw when {
                isAuthFailureText(it) -> AiFailure.Auth(it)
                USAGE_LIMIT.containsMatchIn(it) -> AiFailure.Worker(it, retryable = false)
                else -> AiFailure.Worker(it, retryable = true)
            }
        }
        incomplete?.let { throw AiFailure.Worker("$label response incomplete: $it") }
        if (!terminal) {
            throw AiFailure.Worker("$label stream ended before a terminal response event", retryable = true)
        }
        val texts = StringBuilder()
        val toolCalls = mutableListOf<ToolCall>()
        for (item in finalItems.ifEmpty { doneItems }) {
            collector.collectResponsesItem(item)
            when (item.string("type")) {
                "message" -> for (part in item.array("content").orEmpty().filterIsInstance<JsonObject>()) {
                    if (part.string("type") == "refusal") refused = true
                    if (part.string("type") == "output_text") texts.append(part.string("text").orEmpty())
                }

                "function_call" -> responsesToolCall(item)?.let(toolCalls::add)
            }
        }
        val search = collector.state()
        return ParsedReply(
            text = if (texts.isNotEmpty()) texts.toString() else deltas.toString(),
            toolCalls = toolCalls,
            searched = search.invoked,
            refused = refused,
            citations = search.sources,
            usage = usage,
        )
    }
}

/** A provider error event's text: the worker reads the code and the message together. */
private fun failureText(error: JsonObject, fallback: String): String {
    val code = error.string("code")
    val message = error.string("message")
    return if (code == null && message == null) fallback else "${code.orEmpty()}: ${message.orEmpty()}"
}

/** Codes that mean the account cannot use the model, not that the request was malformed. */
private val USAGE_LIMIT = Regex("usage_limit_reached|usage_not_included|rate_limit_exceeded")
