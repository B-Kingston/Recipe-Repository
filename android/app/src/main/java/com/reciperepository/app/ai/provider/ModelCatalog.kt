package com.reciperepository.app.ai.provider

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.ApiHttp
import com.reciperepository.app.ai.ANTHROPIC_SPEC
import com.reciperepository.app.ai.CLAUDE_PI_PROVIDER
import com.reciperepository.app.ai.CODEX_PI_PROVIDER
import com.reciperepository.app.ai.OPENAI_COMPATIBLE_SPEC
import com.reciperepository.app.ai.ProviderPresets
import com.reciperepository.app.ai.array
import com.reciperepository.app.ai.boolean
import com.reciperepository.app.ai.long
import com.reciperepository.app.ai.string
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/**
 * Model discovery per backend (pi/recipe-worker.ts listEndpointModels). Native
 * endpoints read their own models list; a ChatGPT or Claude subscription reads
 * the app's copy of pi-ai's chat catalogue.
 */
class ModelCatalog(http: OkHttpClient) {

    private val api = ApiHttp(http)

    suspend fun listEndpointModels(spec: String, baseUrl: String = "", apiKey: String = ""): List<String> {
        val preset = ProviderPresets.bySpec(spec)
            ?: throw AiFailure.Configuration("Unsupported AI provider: $spec")
        val key = apiKey.trim()
        val base = baseUrl.trim().trimEnd('/').ifBlank { preset.baseUrl }
        // A custom server may be keyless (a local Ollama or llama.cpp).
        if (base.isEmpty() || key.isEmpty() && spec != OPENAI_COMPATIBLE_SPEC) {
            throw AiFailure.Configuration("Missing apiBaseUrl or apiKey for model discovery.")
        }
        if (spec == ANTHROPIC_SPEC) return anthropicModels(base, key)
        return openAiModels(base, key)
    }

    /** The current models of a subscription, newest first. */
    fun subscriptionModels(provider: String): List<String> = when (provider) {
        CODEX_PI_PROVIDER -> catalogModelIds(CODEX_MODELS)
        CLAUDE_PI_PROVIDER -> catalogModelIds(CLAUDE_MODELS)
        else -> throw AiFailure.Configuration("Unsupported pi provider: $provider")
    }

    private suspend fun anthropicModels(baseUrl: String, apiKey: String): List<String> {
        val ids = mutableListOf<String>()
        var afterId: String? = null
        var page = 0
        while (page < MODEL_LIST_MAX_PAGES) {
            val url = anthropicUrl(baseUrl, "models").toHttpUrl().newBuilder()
                .addQueryParameter("limit", "1000")
                .apply { afterId?.let { addQueryParameter("after_id", it) } }
                .build()
            val body = api.getJson(
                url.toString(),
                mapOf("x-api-key" to apiKey, "anthropic-version" to ANTHROPIC_VERSION),
                secret = apiKey,
            ) as? JsonObject ?: break
            ids += body.array("data").orEmpty().filterIsInstance<JsonObject>().mapNotNull { it.string("id") }
            afterId = if (body.boolean("has_more") == true) body.string("last_id")?.takeIf { it.isNotEmpty() } else null
            if (afterId == null) break
            page += 1
        }
        return ids.filter { it.isNotBlank() }.distinct()
    }

    private suspend fun openAiModels(baseUrl: String, apiKey: String): List<String> {
        val headers = if (apiKey.isEmpty()) emptyMap() else mapOf("Authorization" to "Bearer $apiKey")
        val body = api.getJson("$baseUrl/models", headers, secret = apiKey) as? JsonObject
        val models = body?.array("data").orEmpty().filterIsInstance<JsonObject>()
        return models
            .sortedWith(compareByDescending<JsonObject> { it.long("created") ?: 0 }.thenBy { it.string("id").orEmpty() })
            .mapNotNull { it.string("id")?.takeIf(String::isNotBlank) }
            .distinct()
    }

    private companion object {
        const val MODEL_LIST_MAX_PAGES = 20
        const val ANTHROPIC_VERSION = "2023-06-01"
    }
}

/**
 * Sorted, de-duplicated model ids, newest first so the current generation
 * sits on top. Numbers compare as numbers, so gpt-5.10 comes before gpt-5.9.
 */
fun catalogModelIds(ids: List<String>): List<String> =
    ids.filter { it.isNotBlank() }.distinct().sortedWith(Comparator(::naturalCompare).reversed())

private fun naturalCompare(a: String, b: String): Int {
    var left = 0
    var right = 0
    while (left < a.length && right < b.length) {
        val leftChar = a[left]
        val rightChar = b[right]
        if (leftChar.isDigit() && rightChar.isDigit()) {
            val leftStart = left
            val rightStart = right
            while (left < a.length && a[left].isDigit()) left += 1
            while (right < b.length && b[right].isDigit()) right += 1
            val leftNumber = a.substring(leftStart, left).trimStart('0')
            val rightNumber = b.substring(rightStart, right).trimStart('0')
            val comparison = leftNumber.length.compareTo(rightNumber.length)
                .takeIf { it != 0 }
                ?: leftNumber.compareTo(rightNumber)
            if (comparison != 0) return comparison
        } else {
            if (leftChar != rightChar) return leftChar.compareTo(rightChar)
            left += 1
            right += 1
        }
    }
    return (a.length - left).compareTo(b.length - right)
}

/** pi-ai's openai-codex chat catalogue; in-process clients keep their own copy. */
private val CODEX_MODELS = listOf(
    "gpt-5.3-codex-spark",
    "gpt-5.5",
    "gpt-5.6-luna",
    "gpt-5.6-sol",
    "gpt-5.6-terra",
    "gpt-6-astra",
    "gpt-6-luna",
    "gpt-6-sol",
    "gpt-6.1-sol",
)

/** pi-ai's anthropic chat catalogue; in-process clients keep their own copy. */
private val CLAUDE_MODELS = listOf(
    "claude-fable-5",
    "claude-fable-5-1",
    "claude-haiku-4-5",
    "claude-haiku-4-5-20251001",
    "claude-haiku-5-5",
    "claude-opus-4-5",
    "claude-opus-4-5-20251101",
    "claude-opus-4-6",
    "claude-opus-4-7",
    "claude-opus-4-8",
    "claude-opus-5",
    "claude-opus-5-5",
    "claude-sonnet-4-5",
    "claude-sonnet-4-5-20250929",
    "claude-sonnet-4-6",
    "claude-sonnet-5",
    "claude-sonnet-5-5",
)
