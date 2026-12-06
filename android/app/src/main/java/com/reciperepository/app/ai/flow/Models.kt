package com.reciperepository.app.ai.flow

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.CLAUDE_PI_PROVIDER
import com.reciperepository.app.ai.CODEX_PI_PROVIDER
import com.reciperepository.app.ai.PROVIDER_CLAUDE
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.provider.ModelCatalog
import com.reciperepository.app.data.db.EndpointDao
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.domain.stamp
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How long a discovered endpoint catalogue stays usable (src/ai.rs::MODEL_CATALOGUE_TTL). */
private const val MODEL_CATALOGUE_TTL_MS = 15 * 60 * 1000L

/**
 * The models each provider offers, for Settings (src/ai.rs::discover_models).
 * A subscription's list is the app's built-in catalogue; an endpoint's is
 * discovered once and kept for fifteen minutes, even while a refresh fails.
 */
class ModelDiscovery internal constructor(
    private val catalog: ModelCatalog,
    private val endpoints: EndpointDao,
    private val secrets: SecretStore,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Cached(val models: List<String>, val fetchedAt: Long)

    private val cache = ConcurrentHashMap<String, Cached>()

    // One discovery at a time: the cache is re-checked after waiting, so
    // concurrent Settings reads share the first request instead of repeating it.
    private val discovery = Mutex()

    suspend fun models(provider: String): List<String> {
        val subscription = when (provider) {
            PROVIDER_CODEX -> CODEX_PI_PROVIDER
            PROVIDER_CLAUDE -> CLAUDE_PI_PROVIDER
            else -> null
        }
        if (subscription != null) return catalog.subscriptionModels(subscription)
        fresh(provider)?.let { return it }
        return discovery.withLock {
            fresh(provider)?.let { return@withLock it }
            val fetched = fetch(provider)
            if (fetched.isNotEmpty()) cache[provider] = Cached(fetched, now())
            fetched.ifEmpty { cache[provider]?.models.orEmpty() }
        }
    }

    /** Drops a provider's cached list, for example when its endpoint is deleted or changed. */
    fun forget(provider: String) {
        cache.remove(provider)
    }

    private fun fresh(key: String): List<String>? =
        cache[key]?.takeIf { now() - it.fetchedAt < MODEL_CATALOGUE_TTL_MS }?.models

    private suspend fun fetch(provider: String): List<String> {
        val endpoint = endpoints.find(provider) ?: return emptyList()
        return try {
            catalog.listEndpointModels(endpoint.spec, endpoint.baseUrl, secrets.apiKey(provider).orEmpty())
        } catch (_: AiFailure.Auth) {
            endpoints.markAuthFailed(provider, stamp())
            emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }
}
