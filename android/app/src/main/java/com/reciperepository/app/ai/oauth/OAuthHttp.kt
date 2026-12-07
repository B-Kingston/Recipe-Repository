package com.reciperepository.app.ai.oauth

import com.reciperepository.app.ai.SHORT_TIMEOUT_MS
import com.reciperepository.app.ai.await
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** One auth-server reply; a non-2xx status is for the caller to interpret. */
internal data class OAuthResponse(val status: Int, val text: String, val json: JsonElement?) {
    val ok: Boolean get() = status in 200..299
}

internal suspend fun OkHttpClient.oauthPost(
    url: String,
    contentType: String,
    body: String,
): OAuthResponse {
    val request = Request.Builder()
        .url(url)
        .post(body.toRequestBody(contentType.toMediaType()))
        .header("Accept", "application/json")
        .build()
    val client = newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    return withContext(Dispatchers.IO) {
        val response = client.await(request, SHORT_TIMEOUT_MS, secret = "")
        response.use {
            val text = it.body.string()
            OAuthResponse(it.code, text, runCatching { Json.parseToJsonElement(text) }.getOrNull())
        }
    }
}

/** Characters of an error body a failure message repeats. */
internal const val ERROR_BODY_CHARS = 300

internal fun JsonElement?.objectOrNull(): kotlinx.serialization.json.JsonObject? =
    this as? kotlinx.serialization.json.JsonObject
