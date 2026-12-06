package com.reciperepository.app.ai.flow

import com.reciperepository.app.ai.CLAUDE_PI_PROVIDER
import com.reciperepository.app.ai.CODEX_PI_PROVIDER
import com.reciperepository.app.ai.OPENAI_COMPATIBLE_SPEC
import com.reciperepository.app.ai.PROVIDER_CLAUDE
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.ProviderPreset
import com.reciperepository.app.ai.ProviderPresets
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.ai.oauth.DeviceAuth
import com.reciperepository.app.ai.oauth.ExchangeResult
import com.reciperepository.app.ai.oauth.PollResult
import com.reciperepository.app.data.db.EndpointDao
import com.reciperepository.app.data.db.EndpointEntity
import com.reciperepository.app.data.db.LoginHealthDao
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.repo.headerSafeKey
import com.reciperepository.app.data.repo.maskKey
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.ReasoningEffort
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.domain.trimUnicode
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Whether a provider can generate, and whether it last refused its login. */
data class ProviderHealth(val configured: Boolean, val refused: Boolean)

/** One saved AI endpoint as Settings shows it, never its key. */
data class EndpointSetup(
    val id: String,
    val name: String,
    val model: String,
    val keyMasked: String,
    val defaultModel: String,
    val hasWebSearch: Boolean,
    val keyRejected: Boolean,
    val configured: Boolean,
)

/** The account's search API key, already masked for display; [provider] is "" for none. */
data class WebSearchSetup(val provider: String = "", val keyMasked: String = "")

/** Everything Settings' service cards need, read in one pass (src/main.rs::settings_view). */
data class AiSetupSnapshot(
    val provider: String,
    val effort: ReasoningEffort,
    val codexModel: String,
    val claudeModel: String,
    val codex: ProviderHealth,
    val claude: ProviderHealth,
    val endpoints: List<EndpointSetup>,
    val cleanerProvider: String,
    val cleanerModel: String,
    val cleanerConfigured: Boolean,
    val webSearch: WebSearchSetup,
    /** The saved provider last refused its login. */
    val activeRefused: Boolean,
)

/** A started Codex device flow, with the deadline and poll pace its page uses. */
data class CodexSignIn(
    val deviceAuthId: String,
    val userCode: String,
    val verificationUrl: String,
    val intervalMillis: Long,
    val expiresAtMillis: Long,
)

/** One poll of the device flow (codex-authorise.ts). */
sealed interface CodexPoll {
    data object Pending : CodexPoll

    data object Complete : CodexPoll

    data object Expired : CodexPoll

    /** The status request itself failed; the page retries a few times. */
    data object Unreachable : CodexPoll

    data class Failed(val message: String) : CodexPoll
}

/** A started Claude copy-code flow: the URL to open and the verifier that stays here. */
data class ClaudeSignIn(val url: String, val verifier: String, val expiresAtMillis: Long)

/** What pasting the Claude code came to (main.rs::authorise_claude_exchange). */
sealed interface ClaudeExchange {
    data object Complete : ClaudeExchange

    data object MissingCode : ClaudeExchange

    data object Expired : ClaudeExchange

    data class Failed(val message: String) : ClaudeExchange
}

/**
 * The AI-setup rules Settings drives: which provider and model generate, the
 * endpoint registry, the video cleaner, the web search key, and the two
 * subscription sign-ins. Ports the logic of src/main.rs's settings handlers,
 * so no view or composable owns it. Keys only ever leave [SecretStore] masked.
 */
class AiSetup(
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    private val endpointDao: EndpointDao,
    private val health: LoginHealthDao,
    private val discovery: ModelDiscovery,
    private val logins: AiLogins,
    private val cleaner: MediaCleaner,
    private val codexAuth: CodexAuth,
    private val claudeAuth: ClaudeAuth,
    private val now: () -> Long = System::currentTimeMillis,
) {

    suspend fun snapshot(): AiSetupSnapshot {
        val provider = settings.aiProvider()
        val endpoints = endpointDao.all().map { it.toSetup() }
        val codex = subscriptionHealth(CODEX_PI_PROVIDER)
        val claude = subscriptionHealth(CLAUDE_PI_PROVIDER)
        val activeRefused = when (provider) {
            PROVIDER_CODEX -> codex.refused
            PROVIDER_CLAUDE -> claude.refused
            else -> endpoints.firstOrNull { it.id == provider }?.keyRejected == true
        }
        val webSearchProvider = settings.value(WEB_SEARCH_PROVIDER_SETTING).orEmpty()
        val webSearchKey = secrets.webSearchKey(webSearchProvider)
        return AiSetupSnapshot(
            provider = provider,
            effort = settings.reasoningEffort(),
            codexModel = settings.codexModel(),
            claudeModel = settings.claudeModel(),
            codex = codex,
            claude = claude,
            endpoints = endpoints,
            cleanerProvider = settings.mediaCleanerProvider().orEmpty(),
            cleanerModel = settings.mediaCleanerModel().orEmpty(),
            cleanerConfigured = cleaner.configured(),
            webSearch = if (webSearchKey == null) {
                WebSearchSetup()
            } else {
                WebSearchSetup(webSearchProvider, maskKey(webSearchKey))
            },
            activeRefused = activeRefused,
        )
    }

    /** The models a provider offers; an endpoint's list is discovered and kept even while a refresh fails. */
    suspend fun models(provider: String): List<String> = discovery.models(provider)

    /**
     * Saves the provider, its model, and the effort together, as the server's
     * one Settings form does: nothing is stored until every part is valid.
     */
    suspend fun saveAiSettings(provider: String, model: String, effort: ReasoningEffort) {
        val id = provider.trimUnicode()
        val chosen = model.trimUnicode()
        when (id) {
            PROVIDER_CODEX -> saveSubscriptionModel(PROVIDER_CODEX, chosen, "Codex")
            PROVIDER_CLAUDE -> {
                if (secrets.claudeCredential() == null) {
                    throw AppError.BadRequest("Connect your Claude subscription before selecting it.")
                }
                saveSubscriptionModel(PROVIDER_CLAUDE, chosen, "Claude")
            }
            else -> {
                val endpoint = endpointDao.find(id)?.takeIf { ProviderPresets.bySpec(it.spec) != null }
                    ?: throw AppError.BadRequest("Choose a saved API endpoint.")
                // Any model id is accepted: an endpoint may serve models it does not list.
                if (chosen.isNotEmpty()) endpointDao.updateModel(endpoint.id, chosen, stamp())
            }
        }
        settings.setReasoningEffort(effort)
        settings.setAiProvider(id)
    }

    /**
     * Adds a provider from the picker and makes it active, so adding a key is
     * all it takes to generate with it. Returns the new endpoint's id.
     */
    suspend fun addEndpoint(presetKey: String, baseUrl: String, apiKey: String, model: String): String {
        val preset = ProviderPresets.byKey(presetKey.trimUnicode())
            ?: throw AppError.BadRequest("Choose an AI provider.")
        val url = if (preset.custom) normaliseBaseUrl(baseUrl, "Server URL") else preset.baseUrl
        val endpointModel = if (preset.custom) model.trimUnicode() else ""
        val key = apiKey.trimUnicode()
        if (key.isEmpty() && preset.spec != OPENAI_COMPATIBLE_SPEC) {
            throw AppError.BadRequest("Enter the API key.")
        }
        if (!headerSafeKey(key)) {
            throw AppError.BadRequest("That does not look like an API key: paste the key alone, without spaces.")
        }
        val id = newId()
        val nowStamp = stamp()
        endpointDao.insert(
            EndpointEntity(
                id = id,
                name = endpointName(preset, url),
                spec = preset.spec,
                baseUrl = url,
                model = endpointModel,
                createdAt = nowStamp,
                updatedAt = nowStamp,
                authFailedAt = null,
            ),
        )
        try {
            if (key.isNotEmpty()) secrets.putApiKey(id, key)
        } catch (e: Exception) {
            endpointDao.delete(id)
            throw e
        }
        settings.setAiProvider(id)
        return id
    }

    /**
     * Removes an endpoint with its key and cached models. The active provider
     * falls back to Codex, and a cleaner pointed at it follows the provider again.
     */
    suspend fun deleteEndpoint(id: String) {
        endpointDao.delete(id)
        secrets.deleteApiKey(id)
        discovery.forget(id)
        if (settings.aiProvider() == id) settings.setAiProvider(PROVIDER_CODEX)
        if (settings.mediaCleanerProvider() == id) {
            settings.setMediaCleanerProvider("")
            settings.setMediaCleanerModel("")
        }
    }

    /** Chooses the video cleaner's own provider ("" follows the active one) and model ("" uses its provider's). */
    suspend fun saveCleaner(provider: String, model: String) {
        val id = provider.trimUnicode()
        val known = id.isEmpty() ||
            id == PROVIDER_CODEX ||
            id == PROVIDER_CLAUDE ||
            endpointDao.find(id) != null
        if (!known) throw AppError.BadRequest("Choose a provider for the video cleaner.")
        settings.setMediaCleanerProvider(id)
        settings.setMediaCleanerModel(model.trimUnicode())
    }

    /** Saves the account's own search key, replacing any earlier one. */
    suspend fun addWebSearchKey(provider: String, key: String) {
        val id = provider.trimUnicode()
        if (ProviderPresets.webSearch.none { it.key == id }) {
            throw AppError.BadRequest("Choose a search provider.")
        }
        val apiKey = key.trimUnicode()
        if (apiKey.isEmpty()) throw AppError.BadRequest("Enter the search API key.")
        if (!headerSafeKey(apiKey)) {
            throw AppError.BadRequest("That does not look like a search API key: paste the key alone, without spaces.")
        }
        secrets.putWebSearchKey(id, apiKey)
        settings.set(WEB_SEARCH_PROVIDER_SETTING, id)
    }

    suspend fun removeWebSearchKey() {
        val provider = settings.value(WEB_SEARCH_PROVIDER_SETTING).orEmpty()
        if (provider.isNotEmpty()) secrets.deleteWebSearchKey(provider)
        settings.remove(WEB_SEARCH_PROVIDER_SETTING)
    }

    /** Proves or flags a login: "pi", "claude", or an endpoint id. */
    suspend fun checkLogin(provider: String): LoginCheck = logins.check(provider)

    /**
     * Forgets a subscription sign-in. As on the server, disconnecting Claude
     * while it generates and Codex is still connected switches generation to Codex.
     */
    suspend fun disconnect(provider: String) {
        val piProvider = when (provider) {
            PROVIDER_CODEX -> CODEX_PI_PROVIDER
            PROVIDER_CLAUDE -> CLAUDE_PI_PROVIDER
            else -> throw AppError.NotFound()
        }
        if (provider == PROVIDER_CODEX) {
            secrets.deleteCodexCredential()
        } else {
            secrets.deleteClaudeCredential()
        }
        health.record(piProvider, stamp(), null)
        if (settings.aiProvider() == provider && secrets.codexCredential() != null) {
            settings.setAiProvider(PROVIDER_CODEX)
        }
    }

    suspend fun startCodex(): CodexSignIn {
        val flow = codexAuth.startDeviceFlow()
        return CodexSignIn(
            deviceAuthId = flow.deviceAuthId,
            userCode = flow.userCode,
            verificationUrl = flow.verificationUri,
            // The server's page never polls faster than every two seconds.
            intervalMillis = maxOf(2_000L, flow.intervalSeconds * 1_000L),
            expiresAtMillis = now() + flow.expiresInSeconds * 1_000L,
        )
    }

    suspend fun pollCodex(signIn: CodexSignIn): CodexPoll {
        if (now() > signIn.expiresAtMillis) return CodexPoll.Expired
        val result = try {
            codexAuth.pollDeviceFlow(DeviceAuth(signIn.deviceAuthId, signIn.userCode))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return CodexPoll.Unreachable
        }
        return when (result) {
            is PollResult.Complete -> {
                health.record(CODEX_PI_PROVIDER, stamp(), null)
                CodexPoll.Complete
            }
            PollResult.Pending, PollResult.SlowDown -> CodexPoll.Pending
            is PollResult.Failed -> CodexPoll.Failed(result.message)
        }
    }

    fun startClaude(): ClaudeSignIn {
        val flow = claudeAuth.startFlow()
        return ClaudeSignIn(flow.url, flow.verifier, now() + CLAUDE_FLOW_TTL_MS)
    }

    suspend fun exchangeClaude(signIn: ClaudeSignIn, input: String): ClaudeExchange {
        val code = input.trimUnicode()
        // The server refuses an empty paste before it even looks at the flow.
        if (code.isEmpty()) return ClaudeExchange.MissingCode
        if (now() >= signIn.expiresAtMillis) return ClaudeExchange.Expired
        val result = try {
            claudeAuth.exchangeCode(code, signIn.verifier)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return ClaudeExchange.Failed(CLAUDE_EXCHANGE_FAILED)
        }
        return when (result) {
            is ExchangeResult.Complete -> {
                health.record(CLAUDE_PI_PROVIDER, stamp(), null)
                ClaudeExchange.Complete
            }
            is ExchangeResult.Failed -> ClaudeExchange.Failed(result.message)
        }
    }

    private suspend fun saveSubscriptionModel(provider: String, model: String, label: String) {
        // A blank submission keeps the stored choice, as the server's form does.
        if (model.isEmpty()) return
        if (model !in discovery.models(provider)) {
            throw AppError.BadRequest("Choose a supported $label model.")
        }
        when (provider) {
            PROVIDER_CODEX -> settings.setCodexModel(model)
            PROVIDER_CLAUDE -> settings.setClaudeModel(model)
        }
    }

    private suspend fun subscriptionHealth(piProvider: String): ProviderHealth = ProviderHealth(
        configured = if (piProvider == CODEX_PI_PROVIDER) {
            secrets.codexCredential() != null
        } else {
            secrets.claudeCredential() != null
        },
        refused = health.find(piProvider)?.authFailedAt != null,
    )

    private suspend fun EndpointEntity.toSetup(): EndpointSetup {
        val key = secrets.apiKey(id)
        return EndpointSetup(
            id = id,
            name = name,
            model = model,
            keyMasked = maskKey(key.orEmpty()),
            defaultModel = ProviderPresets.bySpec(spec)?.defaultModel.orEmpty(),
            hasWebSearch = ProviderPresets.endpointHasWebSearch(spec, baseUrl),
            keyRejected = authFailedAt != null,
            configured = !key.isNullOrEmpty() || spec == OPENAI_COMPATIBLE_SPEC,
        )
    }

    /** The provider's label, or a custom server's host, numbered when the name is taken. */
    private suspend fun endpointName(preset: ProviderPreset, baseUrl: String): String {
        val base = if (preset.custom) {
            baseUrl.substringAfter("://", baseUrl).substringBefore('/')
        } else {
            preset.label
        }
        val taken = endpointDao.all().map { it.name }
        var name = base
        var number = 2
        while (name in taken) {
            name = "$base $number"
            number += 1
        }
        return name
    }

    private fun normaliseBaseUrl(raw: String, name: String): String {
        val value = raw.trimUnicode()
        if (value.isEmpty()) throw AppError.BadRequest("$name is required.")
        return parseBaseUrl(value)
            ?: throw AppError.BadRequest(
                "$name must be a web address starting with http:// or https://, such as https://api.example.com/v1.",
            )
    }
}

/** The Claude sign-in flow's lifetime (src/main.rs::CLAUDE_FLOW_TTL). */
private const val CLAUDE_FLOW_TTL_MS = 15 * 60 * 1000L

/** The server's fallback when the exchange helper gives no message of its own. */
private const val CLAUDE_EXCHANGE_FAILED =
    "Claude authorisation could not be completed. Check the code and try again."

/**
 * A required http(s) URL with a host, as the URL parser writes it, without a
 * trailing slash (main.rs::normalise_url). Null when [raw] is not one.
 */
internal fun parseBaseUrl(raw: String): String? {
    val value = raw.trimUnicode()
    if (value.isEmpty()) return null
    val parsed = value.toHttpUrlOrNull() ?: return null
    return parsed.toString().trimEnd('/')
}
