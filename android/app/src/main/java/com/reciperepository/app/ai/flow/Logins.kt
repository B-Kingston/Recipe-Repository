package com.reciperepository.app.ai.flow

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.CLAUDE_PI_PROVIDER
import com.reciperepository.app.ai.CODEX_PI_PROVIDER
import com.reciperepository.app.ai.PROVIDER_CLAUDE
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.ai.provider.ModelCatalog
import com.reciperepository.app.data.db.EndpointDao
import com.reciperepository.app.data.db.LoginHealthDao
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.domain.stamp
import kotlinx.coroutines.CancellationException

/** What a Settings login check found (src/ai.rs::LoginCheck). */
enum class LoginCheck {
    /** The provider accepted the login. */
    Works,

    /** The provider refused it; the login is now flagged in Settings. */
    Refused,

    /** The check could not finish for another reason (network, server error). */
    Failed,
}

/**
 * Proves or flags a login from Settings (src/ai.rs::check_subscription_login
 * and check_endpoint_login). [provider] is an ai_provider value: "pi",
 * "claude", or an endpoint id.
 */
class AiLogins internal constructor(
    private val catalog: ModelCatalog,
    private val endpoints: EndpointDao,
    private val health: LoginHealthDao,
    private val secrets: SecretStore,
    private val codexAuth: CodexAuth,
    private val claudeAuth: ClaudeAuth,
) {

    suspend fun check(provider: String): LoginCheck = when (provider) {
        PROVIDER_CODEX -> checkSubscription(CODEX_PI_PROVIDER) { codexAuth.validCredential() }
        PROVIDER_CLAUDE -> checkSubscription(CLAUDE_PI_PROVIDER) { claudeAuth.validCredential() }
        else -> checkEndpoint(provider)
    }

    /**
     * The stored token is refreshed when it is near expiry; a token a provider
     * revoked early still reads as working until the next real call.
     */
    private suspend fun checkSubscription(provider: String, check: suspend () -> Unit): LoginCheck = try {
        check()
        health.record(provider, stamp(), null)
        LoginCheck.Works
    } catch (_: AiFailure.Auth) {
        val now = stamp()
        health.record(provider, now, now)
        LoginCheck.Refused
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        LoginCheck.Failed
    }

    /** Listing its models with its key proves or flags an endpoint. */
    private suspend fun checkEndpoint(id: String): LoginCheck {
        val endpoint = endpoints.find(id) ?: return LoginCheck.Failed
        return try {
            catalog.listEndpointModels(endpoint.spec, endpoint.baseUrl, secrets.apiKey(id).orEmpty())
            endpoints.markAuthFailed(id, null)
            LoginCheck.Works
        } catch (e: AiFailure.Auth) {
            endpoints.markAuthFailed(id, stamp())
            LoginCheck.Refused
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            LoginCheck.Failed
        }
    }
}
