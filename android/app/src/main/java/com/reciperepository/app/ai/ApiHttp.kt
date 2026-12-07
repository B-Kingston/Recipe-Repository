package com.reciperepository.app.ai

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
 * One HTTP exchange through OkHttp, with the worker's error mapping: a 401 or
 * the provider's refused-key wording means the login was refused, transient
 * statuses are retryable worker failures, and no message ever quotes [secret].
 */
internal class ApiHttp(client: OkHttpClient) {

    // An injected client's defaults (OkHttp's 10 s read timeout) are far below
    // a high-effort generation; the call's timeout owns the deadline.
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

    /**
     * One POST whose successful body is read line by line, never buffered whole
     * (a streamed reply may be minutes long). The call and its body are closed
     * with the coroutine, and a latched cancellation also interrupts a read
     * already under way. A non-2xx reply maps through [httpFailure];
     * [onLine] runs on an IO thread.
     */
    suspend fun postForStream(
        url: String,
        headers: Map<String, String>,
        body: JsonElement,
        secret: String,
        timeoutMs: Long = MODEL_TIMEOUT_MS,
        onLine: (String) -> Unit,
    ) {
        val request = Request.Builder().url(url).apply {
            headers.forEach { (name, value) -> header(name, value) }
            post(body.toString().toRequestBody(JSON))
        }.build()
        withContext(Dispatchers.IO) {
            val call = client.newCall(request)
            val response = call.await(timeoutMs, secret)
            response.use { reply ->
                if (!reply.isSuccessful) {
                    throw httpFailure(reply.code, call.errorDetail(reply, secret), secret)
                }
                val source = reply.body.source()
                val job = coroutineContext[Job]
                call.readCancellable(secret) {
                    while (true) {
                        job?.ensureActive()
                        val line = source.readUtf8Line() ?: break
                        onLine(line)
                    }
                }
            }
        }
    }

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
        return withContext(Dispatchers.IO) {
            val call = client.newCall(request)
            val response = call.await(timeoutMs, secret)
            response.use { reply ->
                if (!reply.isSuccessful) throw httpFailure(reply.code, call.errorDetail(reply, secret), secret)
                call.readCancellable(secret) { reply.body.string() }
            }
        }
    }

    /** An error body, best effort: a failed read keeps the status's own mapping. */
    private suspend fun Call.errorDetail(reply: Response, secret: String): String =
        try {
            readCancellable(secret) { reply.body.string() }
        } catch (_: AiFailure.Worker) {
            ""
        }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}

/**
 * Runs [read] with [this] call cancelled when the coroutine is. The child job
 * completes the moment the enclosing coroutine is cancelled, so the handler can
 * close the socket under a read that is already blocked; the coroutine's own
 * handler would not run until that read returned. Once a read has failed, a
 * cancellation wins, and any transport failure maps through [asAiFailure].
 */
internal suspend fun <T> Call.readCancellable(secret: String, read: () -> T): T {
    val watcher = coroutineContext[Job]?.let { Job(it) }
    val cancellation = watcher?.invokeOnCompletion { cause ->
        if (cause != null) cancel()
    }
    try {
        return read()
    } catch (e: IOException) {
        coroutineContext.ensureActive()
        throw e.asAiFailure(secret)
    } finally {
        cancellation?.dispose()
        watcher?.complete()
    }
}

/**
 * The response, cancelled with the coroutine; a timeout or transport failure
 * becomes an [AiFailure], never a raw exception.
 */
internal suspend fun OkHttpClient.await(request: Request, timeoutMs: Long, secret: String): Response =
    newCall(request).await(timeoutMs, secret)

internal suspend fun Call.await(timeoutMs: Long, secret: String): Response {
    // OkHttp enforces this across the whole exchange, the body read included,
    // which withTimeout alone cannot interrupt.
    timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
    return try {
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { cancel() }
                enqueue(
                    object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            if (continuation.isActive) continuation.resumeWith(Result.failure(e))
                        }

                        override fun onResponse(call: Call, response: Response) {
                            if (continuation.isActive) {
                                continuation.resume(response) { _, value, _ -> value.close() }
                            } else {
                                response.close()
                            }
                        }
                    },
                )
            }
        } ?: throw AiFailure.Worker("API request timed out.", retryable = false)
    } catch (e: IOException) {
        throw e.asAiFailure(secret)
    }
}

/**
 * The worker's transport mapping. OkHttp's call timeout is an
 * [InterruptedIOException] that is not a [SocketTimeoutException]; the worker
 * treats every timeout as final. Anything else is a transport failure worth
 * one retry. The message never quotes [secret].
 */
private fun IOException.asAiFailure(secret: String): AiFailure =
    if (this is InterruptedIOException && this !is SocketTimeoutException) {
        AiFailure.Worker("API request timed out.", retryable = false)
    } else {
        val reason = redact(message ?: "unknown error", secret)
        AiFailure.Worker("API request failed: $reason", retryable = true, cause = this)
    }

/**
 * The worker's status mapping: 401 and a provider's refused-key wording mean
 * the login was refused, transient statuses are retryable worker failures, and
 * no message ever quotes [secret]. The message is cut short as the worker does,
 * but the refusal check sees the whole body.
 */
internal fun httpFailure(status: Int, detail: String, secret: String): AiFailure {
    val redacted = redact(detail, secret)
    val text = redacted.trim().take(300)
    val message = "API returned HTTP $status" + if (text.isEmpty()) "" else ": $text"
    return when {
        status == 401 || isAuthFailureText("HTTP $status: $redacted") -> AiFailure.Auth(message)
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
