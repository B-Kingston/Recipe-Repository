package com.reciperepository.app.ai

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** A model call may take minutes; the worker allows ten (OPENAI_RESPONSE_TIMEOUT_MS). */
internal const val MODEL_TIMEOUT_MS = 600_000L

/** A models list or OAuth exchange has no reason to take long. */
internal const val SHORT_TIMEOUT_MS = 30_000L

/**
 * One HTTP exchange through OkHttp, with the worker's error mapping: 401 and
 * 403 mean the login or key was refused, transient statuses are retryable
 * worker failures, and no message ever quotes [secret].
 */
internal class ApiHttp(client: OkHttpClient) {

    // An injected client's defaults (OkHttp's 10 s read timeout) are far below
    // a high-effort generation; the caller's withTimeout owns the deadline.
    private val client = client.newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    suspend fun postJson(
        url: String,
        headers: Map<String, String>,
        body: JsonElement,
        secret: String,
        timeoutMs: Long = MODEL_TIMEOUT_MS,
    ): JsonElement = parseJsonBody(send(url, headers, body.toString(), secret, timeoutMs))

    suspend fun getJson(
        url: String,
        headers: Map<String, String>,
        secret: String,
        timeoutMs: Long = SHORT_TIMEOUT_MS,
    ): JsonElement = parseJsonBody(send(url, headers, null, secret, timeoutMs))

    suspend fun postForText(
        url: String,
        headers: Map<String, String>,
        body: JsonElement,
        secret: String,
        timeoutMs: Long = MODEL_TIMEOUT_MS,
    ): String = send(url, headers, body.toString(), secret, timeoutMs)

    private suspend fun send(
        url: String,
        headers: Map<String, String>,
        body: String?,
        secret: String,
        timeoutMs: Long,
    ): String {
        val request = Request.Builder().url(url).apply {
            headers.forEach { (name, value) -> header(name, value) }
            if (body == null) get() else post(body.toRequestBody(JSON))
        }.build()
        val response = client.await(request, timeoutMs, secret)
        return response.use {
            val text = it.body.string()
            if (!it.isSuccessful) throw httpFailure(it.code, text, secret)
            text
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}

/**
 * The response, cancelled with the coroutine; a timeout or transport failure
 * becomes an [AiFailure], never a raw exception.
 */
internal suspend fun OkHttpClient.await(request: Request, timeoutMs: Long, secret: String): Response {
    val call = newCall(request)
    // OkHttp enforces this across the whole exchange, the body read included,
    // which withTimeout alone cannot interrupt.
    call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
    return try {
        withTimeout(timeoutMs) {
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(
                    object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            if (continuation.isActive) continuation.resumeWith(Result.failure(e))
                        }

                        override fun onResponse(call: Call, response: Response) {
                            if (continuation.isActive) {
                                continuation.resumeWith(Result.success(response))
                            } else {
                                response.close()
                            }
                        }
                    },
                )
            }
        }
    } catch (e: TimeoutCancellationException) {
        throw AiFailure.Worker("API request timed out.", retryable = false, cause = e)
    } catch (e: IOException) {
        val reason = redact(e.message ?: "unknown error", secret)
        throw AiFailure.Worker("API request failed: $reason", retryable = true, cause = e)
    }
}

/** The worker's status mapping, with an error body cut short as it does. */
internal fun httpFailure(status: Int, detail: String, secret: String): AiFailure {
    val text = redact(detail, secret).trim().take(300)
    val message = "API returned HTTP $status" + if (text.isEmpty()) "" else ": $text"
    return when {
        status == 401 || status == 403 -> AiFailure.Auth(message)
        transientStatus(status) -> AiFailure.Worker(message, retryable = true)
        else -> AiFailure.Worker(message)
    }
}

/** A status the worker retries once (a rate limit, a conflict, a server fault). */
internal fun transientStatus(status: Int): Boolean =
    status == 408 || status == 409 || status == 425 || status == 429 || status >= 500

internal fun parseJsonBody(text: String): JsonElement =
    try {
        Json.parseToJsonElement(text)
    } catch (e: SerializationException) {
        throw AiFailure.Output("The AI provider returned invalid JSON.", cause = e)
    }
