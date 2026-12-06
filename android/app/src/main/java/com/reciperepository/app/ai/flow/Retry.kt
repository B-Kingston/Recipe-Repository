package com.reciperepository.app.ai.flow

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.provider.Completion
import com.reciperepository.app.ai.provider.CompletionRequest
import com.reciperepository.app.data.db.EndpointDao
import com.reciperepository.app.data.db.LoginHealthDao
import com.reciperepository.app.data.repo.DataError
import com.reciperepository.app.data.repo.toAppError
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.stamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Runs the app allows at once (src/ai.rs::AI_WORKER_CONCURRENCY). */
internal const val AI_WORKER_CONCURRENCY = 2

/** How long the server waits before retrying a failed run. */
private const val RETRY_BACKOFF_MS = 500L

// Port of src/ai.rs::login_refused_message
/** What a refused login tells the cook to fix. */
internal fun loginRefusedMessage(login: AiLogin, name: String): String = when (login) {
    is AiLogin.Subscription ->
        "Your $name sign-in has expired or was revoked. Reconnect $name in Settings, then try again."

    is AiLogin.Endpoint ->
        "$name rejected its API key. Remove it in Settings and add it again with a working key, then try again."
}

/**
 * Runs model calls under the app's shared concurrency cap and records whether
 * each login still works. [run] is src/ai.rs::run_with_retry: two attempts, the
 * second after a retryable failure or a reply the caller refused.
 */
internal class AiCalls(
    private val endpoints: EndpointDao,
    private val loginHealth: LoginHealthDao,
) {
    private val slots = Semaphore(AI_WORKER_CONCURRENCY)

    /** One call; a success clears an earlier refusal, as `track_login` does. */
    suspend fun complete(backend: Backend, request: CompletionRequest): Completion {
        val completion = try {
            backend.client.complete(request)
        } catch (e: AiFailure.Auth) {
            record(backend.login, stamp())
            throw e
        }
        record(backend.login, null)
        return completion
    }

    /**
     * [attempt] gets 0 or 1 so a retried request can add the server's retry
     * guidance. A missing login is never retried, and neither is a refused one.
     * [notConfigured] is what a missing configuration becomes (the video
     * cleaner has its own message).
     *
     * One permit covers the whole run (a generation and its retry, or a chat
     * turn with all its tool rounds), as the server holds one worker slot per
     * run rather than per HTTP call.
     */
    suspend fun <T> run(
        backend: Backend,
        notConfigured: AppError = AppError.AiNotConfigured(),
        attempt: suspend (Int) -> T,
    ): T = slots.withPermit {
        for (index in 0..1) {
            val last = index == 1
            try {
                return@withPermit attempt(index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiFailure) {
                when {
                    e is AiFailure.Auth ->
                        throw AppError.AiLoginRefused(loginRefusedMessage(backend.login, backend.name))

                    e is AiFailure.Configuration -> throw notConfigured
                    e.retryable && !last -> delay(RETRY_BACKOFF_MS)
                    else -> throw AppError.Ai()
                }
            } catch (e: AppError) {
                if (last || e !is AppError.Ai) throw e
                delay(RETRY_BACKOFF_MS)
            } catch (e: DataError) {
                throw e.toAppError()
            } catch (_: Exception) {
                throw AppError.Ai()
            }
        }
        throw AppError.Ai()
    }

    /**
     * A refused login is stamped so Settings flags it until a run signs in again.
     * A success clears an existing flag only; it must not rewrite the row's
     * `updated_at` on every call, which would wake every observer of the table.
     */
    private suspend fun record(login: AiLogin, failedAt: String?) {
        val now = stamp()
        when (login) {
            is AiLogin.Subscription ->
                if (failedAt == null) {
                    loginHealth.clearFailure(login.provider, now)
                } else {
                    loginHealth.record(login.provider, now, failedAt)
                }

            is AiLogin.Endpoint -> endpoints.markAuthFailed(login.id, failedAt)
        }
    }
}
