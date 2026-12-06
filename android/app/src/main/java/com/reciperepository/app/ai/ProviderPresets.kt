package com.reciperepository.app.ai

import com.reciperepository.app.domain.NATIVE_SEARCH_BASE_URLS

/** The provider value stored for the Codex (ChatGPT) subscription. */
const val PROVIDER_CODEX = "pi"

/** The provider value stored for the Claude (Pro/Max) subscription. */
const val PROVIDER_CLAUDE = "claude"

/** pi-ai's provider ids; also the credential keys the worker stores. */
const val CODEX_PI_PROVIDER = "openai-codex"
const val CLAUDE_PI_PROVIDER = "anthropic"

const val OPENAI_SPEC = "openai"
const val ANTHROPIC_SPEC = "anthropic"

/** A self-hosted or third-party server speaking OpenAI Chat Completions. */
const val OPENAI_COMPATIBLE_SPEC = "openai-compatible"

/**
 * One choice in Settings' "Add a provider" picker (main.rs ProviderPreset).
 * [spec] is what a client dispatches on; [baseUrl] is empty only for a server
 * the cook must name. The pi-ai providers carry their OpenAI-compatible base
 * URL because the in-process clients need one, where pi-ai knew it for the
 * worker.
 */
data class ProviderPreset(
    val key: String,
    val label: String,
    val spec: String,
    val baseUrl: String,
    val defaultModel: String,
    val custom: Boolean = false,
)

data class WebSearchProvider(val key: String, val label: String)

object ProviderPresets {

    val all: List<ProviderPreset> = listOf(
        ProviderPreset(
            OPENAI_SPEC,
            "OpenAI",
            OPENAI_SPEC,
            NATIVE_SEARCH_BASE_URLS.getValue(OPENAI_SPEC),
            "gpt-5.6-luna",
        ),
        ProviderPreset(
            ANTHROPIC_SPEC,
            "Anthropic",
            ANTHROPIC_SPEC,
            NATIVE_SEARCH_BASE_URLS.getValue(ANTHROPIC_SPEC),
            "claude-sonnet-5-5",
        ),
        preset("google", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-3.8-flash"),
        preset("mistral", "Mistral", "https://api.mistral.ai/v1", "mistral-large-latest"),
        preset("xai", "xAI (Grok)", "https://api.x.ai/v1", "grok-4.7"),
        preset("deepseek", "DeepSeek", "https://api.deepseek.com", "deepseek-v4-pro"),
        preset("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "anthropic/claude-sonnet-5.5"),
        preset("groq", "Groq", "https://api.groq.com/openai/v1", "openai/gpt-oss-120b"),
        preset("together", "Together AI", "https://api.together.xyz/v1", "deepseek-ai/DeepSeek-V4-Pro-0813"),
        preset("fireworks", "Fireworks", "https://api.fireworks.ai/inference/v1", "accounts/fireworks/models/kimi-k3"),
        preset("cerebras", "Cerebras", "https://api.cerebras.ai/v1", "gpt-oss-120b"),
        ProviderPreset(
            "custom-openai",
            "Other server (OpenAI-compatible)",
            OPENAI_COMPATIBLE_SPEC,
            "",
            "",
            custom = true,
        ),
        ProviderPreset(
            "custom-anthropic",
            "Other server (Anthropic-compatible)",
            ANTHROPIC_SPEC,
            "",
            "claude-sonnet-5-5",
            custom = true,
        ),
    )

    val webSearch: List<WebSearchProvider> = listOf(
        WebSearchProvider("brave", "Brave Search"),
        WebSearchProvider("exa", "Exa"),
        WebSearchProvider("tavily", "Tavily"),
    )

    fun byKey(key: String): ProviderPreset? = all.firstOrNull { it.key == key }

    /** The preset a stored spec belongs to; the native preset wins over the
     *  custom one that shares its spec. */
    fun bySpec(spec: String): ProviderPreset? = all.firstOrNull { it.spec == spec }

    fun webSearchLabel(provider: String): String =
        webSearch.firstOrNull { it.key == provider }?.label ?: "Web search"

    /**
     * Whether an endpoint can search the web itself: only the native OpenAI
     * and Anthropic paths attach the provider's search tool, and only at the
     * provider's own API (main.rs endpoint_has_web_search).
     */
    fun endpointHasWebSearch(spec: String, baseUrl: String): Boolean =
        NATIVE_SEARCH_BASE_URLS[spec] == baseUrl.trimEnd('/')

    private fun preset(key: String, label: String, baseUrl: String, defaultModel: String) =
        ProviderPreset(key, label, key, baseUrl, defaultModel)
}
