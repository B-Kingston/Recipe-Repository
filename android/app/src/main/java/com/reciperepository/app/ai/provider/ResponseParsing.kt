package com.reciperepository.app.ai.provider

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.array
import com.reciperepository.app.ai.long
import com.reciperepository.app.ai.obj
import com.reciperepository.app.ai.search.SourceCollector
import com.reciperepository.app.ai.string
import com.reciperepository.app.domain.Source
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What one provider reply reduces to before the caller reads its content. */
internal data class ParsedReply(
    val text: String,
    val toolCalls: List<ToolCall> = emptyList(),
    val searched: Boolean = false,
    val refused: Boolean = false,
    val citations: Map<String, String> = emptyMap(),
    val usage: Usage = Usage(),
)

internal fun ParsedReply.toCompletion(label: String): Completion = Completion(
    label = label,
    text = text,
    toolCalls = toolCalls,
    sources = citations.map { (url, title) -> Source(title.ifBlank { url }, url) },
    searched = searched,
    usage = usage,
)

/** Reduces a Responses API body to what the worker needs (parseResponsesOutput). */
internal fun parseResponsesOutput(body: JsonElement): ParsedReply {
    val root = body.requireObject()
    val collector = SourceCollector()
    val texts = StringBuilder()
    val toolCalls = mutableListOf<ToolCall>()
    var refused = false
    for (item in root.array("output").orEmpty().filterIsInstance<JsonObject>()) {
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
        text = texts.toString(),
        toolCalls = toolCalls,
        searched = search.invoked,
        refused = refused,
        citations = search.sources,
        usage = usageOf(root, "input_tokens", "output_tokens"),
    )
}

/** Reduces a Messages API body to what the worker needs (parseAnthropicOutput). */
internal fun parseAnthropicOutput(body: JsonElement): ParsedReply {
    val root = body.requireObject()
    val collector = SourceCollector()
    val texts = StringBuilder()
    val toolCalls = mutableListOf<ToolCall>()
    for (block in root.array("content").orEmpty().filterIsInstance<JsonObject>()) {
        collector.collectAnthropicBlock(block)
        when (block.string("type")) {
            "text" -> texts.append(block.string("text").orEmpty())
            "tool_use" -> anthropicToolCall(block)?.let(toolCalls::add)
        }
    }
    val search = collector.state()
    return ParsedReply(
        text = texts.toString(),
        toolCalls = toolCalls,
        searched = search.invoked,
        refused = root.string("stop_reason") == "refusal",
        citations = search.sources,
        usage = usageOf(root, "input_tokens", "output_tokens"),
    )
}

/** Reduces a Chat Completions body to what the caller needs. */
internal fun parseChatCompletion(body: JsonElement): ParsedReply {
    val root = body.requireObject()
    val choice = root.array("choices").orEmpty().firstOrNull() as? JsonObject
        ?: throw AiFailure.Output("The AI provider returned no reply.")
    val message = choice.obj("message") ?: throw AiFailure.Output("The AI provider returned no reply.")
    val text = when (val content = message["content"]) {
        is JsonPrimitive -> if (content.isString) content.content else ""
        is JsonArray -> content.filterIsInstance<JsonObject>()
            .filter { it.string("type") == "text" }
            .joinToString("") { it.string("text").orEmpty() }

        else -> ""
    }
    val toolCalls = message.array("tool_calls").orEmpty().filterIsInstance<JsonObject>()
        .mapNotNull(::chatToolCall)
    return ParsedReply(
        text = text,
        toolCalls = toolCalls,
        refused = !message.string("refusal").isNullOrEmpty(),
        usage = usageOf(root, "prompt_tokens", "completion_tokens"),
    )
}

internal fun responsesToolCall(item: JsonObject): ToolCall? {
    val id = item.string("call_id") ?: item.string("id") ?: return null
    val name = item.string("name") ?: return null
    return ToolCall(id, name, argumentsOf(item["arguments"]))
}

private fun anthropicToolCall(block: JsonObject): ToolCall? {
    val id = block.string("id") ?: return null
    val name = block.string("name") ?: return null
    return ToolCall(id, name, block.obj("input") ?: JsonObject(emptyMap()))
}

private fun chatToolCall(entry: JsonObject): ToolCall? {
    val function = entry.obj("function") ?: return null
    val name = function.string("name") ?: return null
    val id = entry.string("id") ?: return null
    return ToolCall(id, name, argumentsOf(function["arguments"]))
}

/** Tool arguments are a JSON string in every API; a malformed one is read as
 *  no arguments rather than failing the whole reply. */
private fun argumentsOf(value: JsonElement?): JsonObject = when (value) {
    is JsonObject -> value
    is JsonPrimitive ->
        (if (value.isString) {
            runCatching { Json.parseToJsonElement(value.content) }.getOrNull() as? JsonObject
        } else {
            null
        }) ?: JsonObject(emptyMap())

    else -> JsonObject(emptyMap())
}

internal fun usageOf(body: JsonObject, input: String, output: String): Usage {
    val usage = body.obj("usage") ?: return Usage()
    return Usage(usage.long(input) ?: 0, usage.long(output) ?: 0)
}

private fun JsonElement.requireObject(): JsonObject =
    this as? JsonObject ?: throw AiFailure.Output("The AI provider returned an invalid response.")
