package com.reciperepository.app.ai.search

import com.reciperepository.app.ai.array
import com.reciperepository.app.ai.obj
import com.reciperepository.app.ai.string
import java.util.LinkedHashMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What the provider's own web search did during one call. */
data class NativeSearchState(val invoked: Boolean, val sources: Map<String, String>)

/**
 * Canonicalizes URLs before citation matching: search providers and models
 * frequently disagree only about a trailing slash or fragment.
 */
fun normalizeSourceUrl(value: String?): String? {
    val trimmed = value?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val url = trimmed.toHttpUrlOrNull() ?: return null
    val path = url.encodedPath
        .let { if (it.length > 1) it.trimEnd('/') else it }
        .ifEmpty { "/" }
    return url.newBuilder().encodedPath(path).fragment(null).build().toString()
}

/** Forces the hosted web_search tool onto a Codex Responses payload. */
fun nativeSearchPayload(payload: JsonObject): JsonObject = JsonObject(
    payload + mapOf(
        "tools" to JsonArray(listOf(webSearchTool("high"))),
        "tool_choice" to buildJsonObject { put("type", "web_search") },
    ),
)

/** Attaches the hosted web_search tool without forcing its use. */
fun optionalSearchPayload(payload: JsonObject): JsonObject =
    JsonObject(payload + ("tools" to JsonArray(listOf(webSearchTool("high")))))

/** Adds the hosted web_search tool beside a Responses payload's own function tools. */
fun responsesSearchPayload(payload: JsonObject): JsonObject =
    JsonObject(payload + ("tools" to JsonArray(toolsOf(payload) + webSearchTool("medium"))))

/**
 * Attaches Anthropic's server-side web_search tool. The tool is never forced:
 * Anthropic rejects a forced tool while extended thinking is on. [maxUses] caps
 * the searches in one request so a long research turn ends with an answer
 * rather than a `pause_turn` the caller cannot continue.
 */
fun anthropicSearchPayload(payload: JsonObject, maxUses: Int? = null): JsonObject {
    val search = buildJsonObject {
        put("type", "web_search_20250305")
        put("name", "web_search")
        if (maxUses != null) put("max_uses", maxUses)
    }
    return JsonObject(payload + ("tools" to JsonArray(toolsOf(payload) + search)))
}

/** Whether a Responses API web_search_call ran to completion. */
fun webSearchCompleted(item: JsonObject): Boolean {
    val status = item["status"]
    val actionType = when (val action = item["action"]) {
        is JsonPrimitive -> if (action.isString) action.content else null
        is JsonObject -> action.string("type")
        else -> null
    }
    return (status is JsonPrimitive && status.content == "completed") ||
        (!item.containsKey("status") && actionType == "search")
}

/** The sources a web_search_call lists on its action; a string action has none. */
fun actionSources(item: JsonObject): List<JsonObject> =
    (item["action"] as? JsonObject)?.array("sources")?.filterIsInstance<JsonObject>().orEmpty()

internal fun webSearchTool(contextSize: String?): JsonObject = buildJsonObject {
    put("type", "web_search")
    if (contextSize != null) put("search_context_size", contextSize)
}

private fun toolsOf(payload: JsonObject): List<JsonElement> =
    (payload["tools"] as? JsonArray).orEmpty()

/**
 * Normalized URL to title for the citations a provider's reply carries,
 * ordered as first seen. A later blank title never erases an earlier one.
 */
internal class SourceCollector {
    var invoked = false
        private set

    private val sources = LinkedHashMap<String, String>()

    fun add(source: JsonObject) = add(source.string("url"), source.string("title"))

    fun markInvoked() {
        invoked = true
    }

    fun add(url: String?, title: String?) {
        val normalized = normalizeSourceUrl(url) ?: return
        val hasTitle = !sources[normalized].isNullOrEmpty()
        if (!sources.containsKey(normalized) || (!hasTitle && !title.isNullOrEmpty())) {
            sources[normalized] = title.orEmpty()
        }
    }

    fun collectResponsesItem(item: JsonObject) {
        when (item.string("type")) {
            "web_search_call" -> {
                if (webSearchCompleted(item)) invoked = true
                actionSources(item).forEach(::add)
            }

            "message" -> item.array("content")?.filterIsInstance<JsonObject>()?.forEach { part ->
                part.array("annotations")?.filterIsInstance<JsonObject>()?.forEach(::addAnnotation)
            }
        }
    }

    fun collectAnthropicBlock(block: JsonObject) {
        when (block.string("type")) {
            "text" -> block.array("citations")?.filterIsInstance<JsonObject>()?.forEach { citation ->
                if (citation.string("type") == "web_search_result_location") add(citation)
            }

            "web_search_tool_result" -> {
                invoked = true
                block.array("content")?.filterIsInstance<JsonObject>()?.forEach { result ->
                    if (result.string("type") == "web_search_result") add(result)
                }
            }
        }
    }

    fun citations(): Map<String, String> = LinkedHashMap(sources)

    fun state(): NativeSearchState = NativeSearchState(invoked, citations())

    /** The documented shape carries url/title on the annotation; the nested
     *  url_citation object is accepted defensively for shape variants. */
    private fun addAnnotation(annotation: JsonObject) {
        add(annotation.obj("url_citation") ?: annotation)
    }
}
