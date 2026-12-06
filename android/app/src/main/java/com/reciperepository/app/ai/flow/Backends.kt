package com.reciperepository.app.ai.flow

import com.reciperepository.app.ai.ANTHROPIC_SPEC
import com.reciperepository.app.ai.CLAUDE_PI_PROVIDER
import com.reciperepository.app.ai.CODEX_PI_PROVIDER
import com.reciperepository.app.ai.OPENAI_COMPATIBLE_SPEC
import com.reciperepository.app.ai.OPENAI_SPEC
import com.reciperepository.app.ai.PROVIDER_CLAUDE
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.ProviderPresets
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.ai.provider.AnthropicAuth
import com.reciperepository.app.ai.provider.AnthropicMessagesClient
import com.reciperepository.app.ai.provider.CODEX_BASE_URL
import com.reciperepository.app.ai.provider.ModelClient
import com.reciperepository.app.ai.provider.OpenAiCompatibleClient
import com.reciperepository.app.ai.provider.OpenAiResponsesClient
import com.reciperepository.app.ai.provider.ResponsesAuth
import com.reciperepository.app.data.db.EndpointDao
import com.reciperepository.app.data.repo.DEFAULT_CLAUDE_MODEL
import com.reciperepository.app.data.repo.DEFAULT_CODEX_MODEL
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.NATIVE_SEARCH_BASE_URLS
import com.reciperepository.app.domain.ReasoningEffort
import com.reciperepository.app.domain.SearchMode
import okhttp3.OkHttpClient

/** The subscription whose stored credential a run signs in with. */
internal sealed interface AiLogin {
    data class Subscription(val provider: String) : AiLogin

    data class Endpoint(val id: String) : AiLogin
}

/** A resolved provider: the client, model and search posture every AI flow runs with. */
internal data class Backend(
    val client: ModelClient,
    val model: String,
    val effort: ReasoningEffort,
    /** Whether the provider can search the web itself (any subscription, a native endpoint). */
    val hasWebSearch: Boolean,
    val login: AiLogin,
    /** The name Settings shows and a refusal message uses. */
    val name: String,
) {
    /** The search posture this backend can honour; only the provider's own API serves its search tool. */
    fun searchMode(wanted: SearchMode): SearchMode = if (hasWebSearch) wanted else SearchMode.Off
}

/**
 * Turns the saved AI settings into a ready client (src/ai.rs::resolve_backend).
 * One local user means the settings are simply this device's.
 */
internal class AiBackends(
    private val http: OkHttpClient,
    private val settings: SettingsRepository,
    private val endpoints: EndpointDao,
    private val secrets: SecretStore,
    private val codexAuth: CodexAuth,
    private val claudeAuth: ClaudeAuth,
) {

    /**
     * The active provider's backend. [provider] overrides the saved choice (the
     * video cleaner may run on its own), and [model] overrides its model.
     */
    suspend fun resolve(provider: String? = null, model: String? = null): Backend {
        val effort = settings.reasoningEffort()
        return when (val chosen = provider ?: settings.aiProvider()) {
            PROVIDER_CODEX -> codexBackend(model ?: settings.codexModel().ifBlank { DEFAULT_CODEX_MODEL }, effort)
            PROVIDER_CLAUDE -> claudeBackend(model ?: settings.claudeModel().ifBlank { DEFAULT_CLAUDE_MODEL }, effort)
            else -> endpointBackend(chosen, model, effort)
        }
    }

    private fun codexBackend(model: String, effort: ReasoningEffort): Backend {
        if (secrets.codexCredential() == null) throw AppError.AiNotConfigured()
        val client = OpenAiResponsesClient(
            http,
            CODEX_BASE_URL,
            auth = {
                val credential = codexAuth.validCredential()
                ResponsesAuth.Codex(credential.access, credential.accountId)
            },
            model = model,
        )
        return Backend(client, model, effort, hasWebSearch = true, AiLogin.Subscription(CODEX_PI_PROVIDER), "ChatGPT (Codex)")
    }

    private fun claudeBackend(model: String, effort: ReasoningEffort): Backend {
        if (secrets.claudeCredential() == null) throw AppError.AiNotConfigured()
        val client = AnthropicMessagesClient(
            http,
            NATIVE_SEARCH_BASE_URLS.getValue(ANTHROPIC_SPEC),
            auth = { AnthropicAuth.OAuth(claudeAuth.validAccessToken()) },
            model = model,
        )
        return Backend(client, model, effort, hasWebSearch = true, AiLogin.Subscription(CLAUDE_PI_PROVIDER), "Claude")
    }

    private suspend fun endpointBackend(id: String, modelOverride: String?, effort: ReasoningEffort): Backend {
        val endpoint = endpoints.find(id) ?: throw AppError.AiNotConfigured()
        // A blank stored model falls back to the preset's default, as endpoint_model does.
        val model = modelOverride
            ?: endpoint.model.trim().ifEmpty { ProviderPresets.bySpec(endpoint.spec)?.defaultModel.orEmpty() }
        val key = secrets.apiKey(id).orEmpty().trim()
        val baseUrl = endpoint.baseUrl.trim()
        if (baseUrl.isEmpty() || model.isEmpty()) throw AppError.AiNotConfigured()
        // A custom OpenAI-compatible server may be keyless (a local Ollama or llama.cpp).
        if (endpoint.spec != OPENAI_COMPATIBLE_SPEC && key.isEmpty()) throw AppError.AiNotConfigured()
        val client = when (endpoint.spec) {
            OPENAI_SPEC -> OpenAiResponsesClient(http, baseUrl, { ResponsesAuth.ApiKey(key) }, model)
            ANTHROPIC_SPEC -> AnthropicMessagesClient(http, baseUrl, { AnthropicAuth.ApiKey(key) }, model)
            else -> OpenAiCompatibleClient(http, baseUrl, key.ifEmpty { null }, model, label = endpoint.name)
        }
        return Backend(
            client = client,
            model = model,
            effort = effort,
            hasWebSearch = ProviderPresets.endpointHasWebSearch(endpoint.spec, baseUrl),
            login = AiLogin.Endpoint(endpoint.id),
            name = endpoint.name,
        )
    }
}
