package com.reciperepository.app.ai.oauth

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.isAuthFailureText
import com.reciperepository.app.ai.obj
import com.reciperepository.app.ai.string
import com.reciperepository.app.ai.transientStatus
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.domain.AppJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

/** The device code a started Codex flow polls with. */
data class DeviceAuth(val deviceAuthId: String, val userCode: String)

/** A started device flow: what to show the cook and how often to poll. */
data class DeviceFlow(
    val deviceAuthId: String,
    val userCode: String,
    val verificationUri: String,
    val intervalSeconds: Int,
    val expiresInSeconds: Int,
)

/** One poll attempt's outcome. */
sealed interface PollResult {
    data class Complete(val credential: CodexCredential) : PollResult

    data object Pending : PollResult

    data object SlowDown : PollResult

    data class Failed(val message: String) : PollResult
}

/** The Codex OAuth credential in pi's credential-store shape. */
@Serializable
data class CodexCredential(
    val type: String = "oauth",
    val access: String,
    val refresh: String,
    val expires: Long,
    val accountId: String,
)

/**
 * The OpenAI Codex (ChatGPT) device-code flow and its token refresh, ported
 * from pi/codex-auth.ts. The credential is persisted as JSON through
 * [SecretStore]; nothing is logged.
 */
class CodexAuth(
    private val http: OkHttpClient,
    private val secrets: SecretStore,
    private val tokenUrl: String = TOKEN_URL,
    private val userCodeUrl: String = DEVICE_USER_CODE_URL,
    private val deviceTokenUrl: String = DEVICE_TOKEN_URL,
    private val now: () -> Long = System::currentTimeMillis,
) {

    suspend fun startDeviceFlow(): DeviceFlow {
        val response = http.oauthPost(
            userCodeUrl,
            "application/json",
            buildJsonObject { put("client_id", CLIENT_ID) }.toString(),
        )
        if (!response.ok) {
            throw AiFailure.Worker(
                "Device code request failed with status ${response.status}",
                retryable = transientStatus(response.status),
            )
        }
        val json = response.json.objectOrNull()
            ?: throw AiFailure.Worker("Invalid device code response: it lacks a device_auth_id, user_code, or interval.")
        val deviceAuthId = json.string("device_auth_id")
        val userCode = json.string("user_code")
        val interval = intervalSeconds(json["interval"])
        if (deviceAuthId.isNullOrEmpty() || userCode.isNullOrEmpty() || interval == null) {
            throw AiFailure.Worker("Invalid device code response: it lacks a device_auth_id, user_code, or interval.")
        }
        return DeviceFlow(
            deviceAuthId = deviceAuthId,
            userCode = userCode,
            verificationUri = DEVICE_VERIFICATION_URI,
            intervalSeconds = interval,
            expiresInSeconds = DEVICE_CODE_TIMEOUT_SECONDS,
        )
    }

    suspend fun pollDeviceFlow(device: DeviceAuth): PollResult {
        val response = http.oauthPost(
            deviceTokenUrl,
            "application/json",
            buildJsonObject {
                put("device_auth_id", device.deviceAuthId)
                put("user_code", device.userCode)
            }.toString(),
        )
        if (response.ok) {
            val json = response.json.objectOrNull()
            val code = json?.string("authorization_code")
            val verifier = json?.string("code_verifier")
            if (code.isNullOrEmpty() || verifier.isNullOrEmpty()) {
                return PollResult.Failed("Invalid device auth token response")
            }
            return try {
                val credential = exchangeAuthorizationCode(code, verifier)
                secrets.putCodexCredential(AppJson.encodeToString(credential))
                PollResult.Complete(credential)
            } catch (e: AiFailure) {
                PollResult.Failed(e.message ?: "The token exchange failed.")
            }
        }
        if (response.status == 403 || response.status == 404) return PollResult.Pending
        return when (errorCode(response.json.objectOrNull())) {
            "deviceauth_authorization_pending" -> PollResult.Pending
            "slow_down" -> PollResult.SlowDown
            else -> PollResult.Failed(
                "Device auth failed with status ${response.status}" +
                    if (response.text.isEmpty()) "" else ": ${response.text.take(ERROR_BODY_CHARS)}",
            )
        }
    }

    /** The token and account id of a usable credential, refreshing it first when it is near expiry. */
    suspend fun validCredential(): CodexCredential = refreshLock.withLock {
        val storedJson = secrets.codexCredential() ?: throw AiFailure.Configuration(NOT_LOGGED_IN)
        val stored = decode(storedJson)
        if (stored.expires - REFRESH_MARGIN_MS > now()) return@withLock stored
        refreshAndStore(storedJson, stored)
    }

    /** Refreshes the stored token now, whatever its expiry, so Settings can prove the login (src/ai.rs::check_subscription_login). */
    suspend fun forceRefresh(): CodexCredential = refreshLock.withLock {
        val storedJson = secrets.codexCredential() ?: throw AiFailure.Configuration(NOT_LOGGED_IN)
        refreshAndStore(storedJson, decode(storedJson))
    }

    suspend fun validAccessToken(): String = validCredential().access

    private fun decode(json: String): CodexCredential =
        runCatching { AppJson.decodeFromString<CodexCredential>(json) }.getOrNull()
            ?: throw AiFailure.Configuration(NOT_LOGGED_IN)

    private suspend fun refreshAndStore(storedJson: String, stored: CodexCredential): CodexCredential {
        val refreshed = refresh(stored)
        // The server writes a refreshed token back only over the credential the
        // run started from; a login replaced meanwhile must win.
        if (secrets.codexCredential() == storedJson) {
            secrets.putCodexCredential(AppJson.encodeToString(refreshed))
        }
        return refreshed
    }

    private suspend fun exchangeAuthorizationCode(code: String, verifier: String): CodexCredential {
        val response = http.oauthPost(
            tokenUrl,
            "application/x-www-form-urlencoded",
            form(
                "grant_type" to "authorization_code",
                "client_id" to CLIENT_ID,
                "code" to code,
                "code_verifier" to verifier,
                "redirect_uri" to DEVICE_REDIRECT_URI,
            ),
        )
        if (!response.ok) {
            throw AiFailure.Worker(
                "Token exchange failed with status ${response.status}" +
                    if (response.text.isEmpty()) "" else ": ${response.text.take(ERROR_BODY_CHARS)}",
                retryable = transientStatus(response.status),
            )
        }
        val token = response.json.objectOrNull()
        val access = token?.string("access_token")
        val refresh = token?.string("refresh_token")
        val expiresIn = token?.seconds("expires_in")
        if (access == null || refresh == null || expiresIn == null) {
            throw AiFailure.Output("Token response missing access_token, refresh_token, or expires_in")
        }
        val accountId = accountId(access)
            ?: throw AiFailure.Worker("Failed to extract accountId from token")
        return CodexCredential(
            access = access,
            refresh = refresh,
            expires = now() + expiresIn * 1000,
            accountId = accountId,
        )
    }

    private suspend fun refresh(credential: CodexCredential): CodexCredential {
        val response = http.oauthPost(
            tokenUrl,
            "application/x-www-form-urlencoded",
            form(
                "grant_type" to "refresh_token",
                "refresh_token" to credential.refresh,
                "client_id" to CLIENT_ID,
            ),
        )
        if (!response.ok) {
            val detail = if (response.text.isEmpty()) "" else ": ${response.text.take(ERROR_BODY_CHARS)}"
            val message = "OAuth refresh failed for $CODEX_PI_PROVIDER: token refresh failed with status ${response.status}$detail"
            // A 429, a timeout or a 5xx is a failed refresh, not a refused login:
            // a phone that loses signal must not flag the subscription.
            val refused = (response.status in 400..499 && response.status !in REFRESH_RETRY_STATUSES) ||
                isAuthFailureText("HTTP ${response.status}: ${response.text}")
            throw if (refused) {
                AiFailure.Auth(message)
            } else {
                AiFailure.Worker(message, retryable = transientStatus(response.status))
            }
        }
        val token = response.json.objectOrNull()
        val access = token?.string("access_token")
        val refresh = token?.string("refresh_token")
        val expiresIn = token?.seconds("expires_in")
        val accountId = access?.let(::accountId)
        if (access == null || refresh == null || expiresIn == null || accountId == null) {
            throw AiFailure.Auth(
                "OAuth refresh failed for $CODEX_PI_PROVIDER: the token response was incomplete.",
            )
        }
        return CodexCredential(
            access = access,
            refresh = refresh,
            expires = now() + expiresIn * 1000,
            accountId = accountId,
        )
    }

    private companion object {
        const val CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"
        const val DEVICE_USER_CODE_URL = "https://auth.openai.com/api/accounts/deviceauth/usercode"
        const val DEVICE_TOKEN_URL = "https://auth.openai.com/api/accounts/deviceauth/token"
        const val TOKEN_URL = "https://auth.openai.com/oauth/token"
        const val DEVICE_VERIFICATION_URI = "https://auth.openai.com/codex/device"
        const val DEVICE_REDIRECT_URI = "https://auth.openai.com/deviceauth/callback"
        const val DEVICE_CODE_TIMEOUT_SECONDS = 15 * 60
        const val CODEX_PI_PROVIDER = "openai-codex"
        const val NOT_LOGGED_IN =
            "Pi is not logged in to ChatGPT. Authorise Codex from the Settings page."

        /** Refresh a token before it lapses in the middle of a long generation. */
        const val REFRESH_MARGIN_MS = 5 * 60 * 1000

        /** 4xx statuses that mean "try again later", not "the login was refused". */
        val REFRESH_RETRY_STATUSES = setOf(408, 425, 429)

        /** One refresh at a time: two parallel runs must not spend the same
         *  rotating refresh token, or the provider revokes the login. */
        val refreshLock = Mutex()
    }
}

private fun form(vararg fields: Pair<String, String>): String =
    fields.joinToString("&") { (name, value) -> "$name=${java.net.URLEncoder.encode(value, "UTF-8")}" }

private fun intervalSeconds(value: kotlinx.serialization.json.JsonElement?): Int? {
    val primitive = value as? JsonPrimitive ?: return null
    val seconds = primitive.content.trim().toDoubleOrNull() ?: return null
    if (!seconds.isFinite() || seconds < 0) return null
    return seconds.toInt()
}

private fun JsonObject.seconds(name: String): Long? {
    val primitive = this[name] as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    val seconds = primitive.content.toDoubleOrNull() ?: return null
    if (!seconds.isFinite() || seconds < 0) return null
    return seconds.toLong()
}

private fun errorCode(json: JsonObject?): String? =
    json?.obj("error")?.string("code") ?: json?.string("error")

private const val ACCOUNT_CLAIM_PATH = "https://api.openai.com/auth"

private fun accountId(accessToken: String): String? {
    val parts = accessToken.split(".")
    if (parts.size != 3) return null
    val payload = parts[1] + "=".repeat((4 - parts[1].length % 4) % 4)
    val text = runCatching {
        String(java.util.Base64.getUrlDecoder().decode(payload), Charsets.UTF_8)
    }.getOrNull() ?: return null
    val claims = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
    val accountId = claims.obj(ACCOUNT_CLAIM_PATH)?.string("chatgpt_account_id")
    return accountId?.takeIf { it.isNotEmpty() }
}
