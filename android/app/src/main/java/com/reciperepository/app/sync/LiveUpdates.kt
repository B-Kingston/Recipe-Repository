package com.reciperepository.app.sync

import com.reciperepository.app.data.repo.SecretStore
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * GET /v1/live: WebSocket on the cloud hub and SSE on self-hosted hubs, both
 * sending `{"next": rev}`. Reconnects with backoff while the app is in the
 * foreground and the link exists.
 */
class LiveUpdates(
    http: OkHttpClient,
    private val secrets: SecretStore,
    private val scope: CoroutineScope,
    private val onLiveUpdate: (Long) -> Unit,
) {
    private val client = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private var config: String? = null
    private var job: Job? = null

    @Volatile
    private var call: Call? = null
    @Volatile
    private var socket: WebSocket? = null

    fun start(hub: HubKind, baseUrl: String) {
        val token = secrets.get(SyncEngine.TOKEN_SECRET) ?: return
        val nextConfig = "${hub.wire}|$baseUrl|$token"
        if (nextConfig == config && job?.isActive == true) return
        stop()
        config = nextConfig
        job = scope.launch {
            var backoff = 2_000L
            while (currentCoroutineContext().isActive) {
                try {
                    when (hub) {
                        HubKind.Cloud -> connectWebSocket(baseUrl.trimEnd('/'), token)
                        HubKind.Server -> connectSse(baseUrl.trimEnd('/'), token)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Reconnect below; the periodic job still covers sync.
                }
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }

    fun stop() {
        config = null
        job?.cancel()
        job = null
        socket?.cancel()
        socket = null
        call?.cancel()
        call = null
    }

    private fun authRequest(url: String, token: String): Request =
        Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "text/event-stream")
            .build()

    private suspend fun connectWebSocket(baseUrl: String, token: String) {
        val request = Request.Builder()
            .url("$baseUrl/v1/live")
            .header("Authorization", "Bearer $token")
            .build()
        suspendCancellableCoroutine<Unit> { continuation ->
            val listener = object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    parseNext(text)?.let(onLiveUpdate)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (continuation.isActive) continuation.resume(Unit)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
            val ws = client.newWebSocket(request, listener)
            socket = ws
            continuation.invokeOnCancellation {
                ws.cancel()
                if (socket === ws) socket = null
            }
        }
    }

    private suspend fun connectSse(baseUrl: String, token: String) = withContext(Dispatchers.IO) {
        val request = authRequest("$baseUrl/v1/live", token)
        val current = client.newCall(request)
        call = current
        try {
            current.execute().use { response ->
                if (!response.isSuccessful) return@withContext
                val source = response.body.source()
                while (currentCoroutineContext().isActive) {
                    val line = source.readUtf8Line() ?: break
                    if (line.startsWith("data:")) {
                        val data = line.removePrefix("data:").trim()
                        parseNext(data)?.let(onLiveUpdate)
                    }
                }
            }
        } finally {
            if (call === current) call = null
        }
    }

    private fun parseNext(text: String): Long? {
        val obj = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        val primitive = obj["next"] as? JsonPrimitive ?: return null
        if (primitive.isString) return null
        return primitive.content.toLongOrNull()
    }
}
