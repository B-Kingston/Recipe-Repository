package com.reciperepository.app.ai.search

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.array
import com.reciperepository.app.ai.await
import com.reciperepository.app.ai.obj
import com.reciperepository.app.ai.readCancellable
import com.reciperepository.app.ai.redact
import com.reciperepository.app.ai.string
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** The cook's search key, as Settings stores it. */
data class WebSearchConfig(val provider: String, val apiKey: String)

/** One search result, the same for every provider. */
data class SearchResult(val title: String, val url: String, val snippet: String)

/**
 * Web search through the account's search API, for models with no web search
 * of their own (pi/web-search.ts). Each provider is one adapter that turns a
 * query into a request and the response into results.
 */
class WebSearch(
    private val http: OkHttpClient,
    private val baseUrls: Map<String, String> = DEFAULT_BASE_URLS,
) {

    suspend fun search(config: WebSearchConfig, query: String): List<SearchResult> {
        val provider = PROVIDERS[config.provider]
            ?: throw AiFailure.Configuration("Unknown search provider ${config.provider}.")
        // A key travels in a header: anything but printable ASCII is not a key.
        if (config.apiKey.isEmpty() || config.apiKey.any { it !in '!'..'~' }) {
            throw AiFailure.Worker(
                "${provider.label} cannot use the saved search key: it has spaces or characters a key never has.",
            )
        }
        val baseUrl = baseUrls[config.provider]
            ?: throw AiFailure.Configuration("Unknown search provider ${config.provider}.")
        // A refused search key is not a refused model login, so only a
        // transport failure reaches this mapping.
        fun unreachable(cause: AiFailure.Worker): AiFailure.Worker {
            val reason = cause.cause?.message?.let { redact(it, config.apiKey) } ?: "timed out"
            return AiFailure.Worker("${provider.label} could not be reached ($reason).", cause = cause)
        }
        val request = provider.request(baseUrl, query, config.apiKey, RESULT_COUNT).toHttpRequest()
        val call = http.newCall(request)
        val response = try {
            withContext(Dispatchers.IO) { call.await(SEARCH_TIMEOUT_MS, config.apiKey) }
        } catch (e: AiFailure.Worker) {
            throw unreachable(e)
        }
        response.use { reply ->
            if (reply.code == 401 || reply.code == 403) {
                throw AiFailure.Worker("${provider.label} rejected the search API key.")
            }
            if (!reply.isSuccessful) {
                throw AiFailure.Worker("${provider.label} search failed with HTTP ${reply.code}.")
            }
            val body = try {
                withContext(Dispatchers.IO) {
                    call.readCancellable(config.apiKey) { reply.body.string() }
                }
            } catch (e: AiFailure.Worker) {
                throw unreachable(e)
            }
            val json = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(body) }.getOrNull()
                ?: throw AiFailure.Output("${provider.label} returned a response that is not JSON.")
            // kotlinx's element parser accepts a bare unquoted word, which an
            // HTML error page is; no search API answers with a scalar.
            if (json is JsonPrimitive && json !is JsonNull) {
                throw AiFailure.Output("${provider.label} returned a response that is not JSON.")
            }
            return provider.results(json)
                .filter { it.url.startsWith("https://") || it.url.startsWith("http://") }
                .take(RESULT_COUNT)
                .map { result ->
                    val snippet = plain(result.snippet)
                    SearchResult(
                        title = plain(result.title).ifEmpty { result.url },
                        url = result.url,
                        snippet = if (snippet.length > SNIPPET_CHARS) {
                            snippet.take(SNIPPET_CHARS).trimEnd() + "…"
                        } else {
                            snippet
                        },
                    )
                }
        }
    }

    private companion object {
        val DEFAULT_BASE_URLS = mapOf(
            "brave" to "https://api.search.brave.com",
            "exa" to "https://api.exa.ai",
            "tavily" to "https://api.tavily.com",
        )
    }
}

/** Results the model gets per search. */
private const val RESULT_COUNT = 6

/** Characters of each result's snippet the model gets. */
private const val SNIPPET_CHARS = 700

private const val SEARCH_TIMEOUT_MS = 20_000L

/** The account's search key when it names a provider the app knows. */
fun webSearchConfig(value: JsonElement?): WebSearchConfig? {
    val fields = value as? JsonObject ?: return null
    val provider = fields.string("provider")?.trim().orEmpty()
    val apiKey = fields.string("apiKey")?.trim().orEmpty()
    return if (PROVIDERS.containsKey(provider) && apiKey.isNotEmpty()) WebSearchConfig(provider, apiKey) else null
}

/** The web_search tool result: numbered results with their URLs. */
fun formatSearchResults(query: String, results: List<SearchResult>): String {
    if (results.isEmpty()) return "No web results for \"$query\"."
    val listing = results.mapIndexed { index, result ->
        "${index + 1}. ${result.title}\n${result.url}" + if (result.snippet.isEmpty()) "" else "\n${result.snippet}"
    }
    return (listOf("Web results for \"$query\":") + listing).joinToString("\n\n")
}

private data class SearchRequest(
    val url: String,
    val headers: Map<String, String>,
    val body: JsonObject?,
) {
    fun toHttpRequest(): Request {
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.header(name, value) }
        body?.let { builder.post(it.toString().toRequestBody("application/json".toMediaType())) }
        return builder.build()
    }
}

private class SearchProvider(
    val label: String,
    val request: (baseUrl: String, query: String, apiKey: String, count: Int) -> SearchRequest,
    val results: (JsonElement) -> List<SearchResult>,
)

private val PROVIDERS = mapOf(
    "brave" to SearchProvider(
        label = "Brave Search",
        request = { baseUrl, query, apiKey, count ->
            val url = baseUrl.trimEnd('/').toHttpUrl().newBuilder()
                .addPathSegments("res/v1/web/search")
                .addQueryParameter("q", query)
                .addQueryParameter("count", count.toString())
                .addQueryParameter("extra_snippets", "true")
                .build()
            SearchRequest(
                url.toString(),
                mapOf("Accept" to "application/json", "X-Subscription-Token" to apiKey),
                null,
            )
        },
        results = { body ->
            (body as? JsonObject)?.obj("web")?.array("results").orEmpty()
                .filterIsInstance<JsonObject>()
                .map { entry ->
                    val snippets = listOf(entry.string("description").orEmpty()) +
                        entry.array("extra_snippets").orEmpty().mapNotNull { primitiveText(it) }
                    SearchResult(
                        title = entry.string("title").orEmpty(),
                        url = entry.string("url").orEmpty(),
                        snippet = snippets.filter { it.isNotEmpty() }.joinToString(" … "),
                    )
                }
        },
    ),
    "exa" to SearchProvider(
        label = "Exa",
        request = { baseUrl, query, apiKey, count ->
            SearchRequest(
                "${baseUrl.trimEnd('/')}/search",
                jsonHeaders(apiKey, "x-api-key"),
                buildJsonObject {
                    put("query", query)
                    put("numResults", count)
                    put("type", "auto")
                    put("contents", buildJsonObject {
                        put("highlights", buildJsonObject { put("maxCharacters", SNIPPET_CHARS) })
                    })
                },
            )
        },
        results = { body ->
            (body as? JsonObject)?.array("results").orEmpty().filterIsInstance<JsonObject>().map { entry ->
                val highlights = entry.array("highlights").orEmpty().mapNotNull { primitiveText(it) }
                    .filter { it.isNotEmpty() }
                SearchResult(
                    title = entry.string("title").orEmpty(),
                    url = entry.string("url").orEmpty(),
                    snippet = highlights.joinToString(" … ").ifEmpty { entry.string("text").orEmpty() },
                )
            }
        },
    ),
    "tavily" to SearchProvider(
        label = "Tavily",
        request = { baseUrl, query, apiKey, count ->
            SearchRequest(
                "${baseUrl.trimEnd('/')}/search",
                jsonHeaders(apiKey, "Authorization", "Bearer $apiKey"),
                buildJsonObject {
                    put("query", query)
                    put("max_results", count)
                    put("search_depth", "basic")
                },
            )
        },
        results = { body ->
            (body as? JsonObject)?.array("results").orEmpty().filterIsInstance<JsonObject>().map { entry ->
                SearchResult(
                    title = entry.string("title").orEmpty(),
                    url = entry.string("url").orEmpty(),
                    snippet = entry.string("content").orEmpty(),
                )
            }
        },
    ),
)

private fun jsonHeaders(apiKey: String, name: String, value: String = apiKey): Map<String, String> = mapOf(
    "Content-Type" to "application/json",
    "Accept" to "application/json",
    name to value,
)

private fun primitiveText(value: JsonElement): String? =
    (value as? JsonPrimitive)?.takeIf { it.isString }?.content

private val TAG = Regex("<[^>]*>")
private val ENTITY = Regex("&(amp|quot|#39|lt|gt);")
private val WHITESPACE = Regex("\\s+")
private val ENTITIES = mapOf(
    "amp" to "&",
    "quot" to "\"",
    "#39" to "'",
    "lt" to "<",
    "gt" to ">",
)

/**
 * Plain text from a snippet that may carry markup (Brave bolds matches). Tags
 * go first, then entities in one pass, so "&amp;lt;" stays "&lt;" and an
 * escaped "&lt;b&gt;" stays the text "<b>".
 */
internal fun plain(value: String): String = value
    .replace(TAG, "")
    .replace(ENTITY) { ENTITIES.getValue(it.groupValues[1]) }
    .replace(WHITESPACE, " ")
    .trim()
