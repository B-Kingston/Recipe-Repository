package com.reciperepository.app.ai.oauth

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.isAuthFailureText
import com.reciperepository.app.ai.string
import com.reciperepository.app.ai.transientStatus
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.domain.AppJson
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** A started Claude copy-code flow: the URL to open and the verifier it keeps. */
data class ClaudeFlow(val url: String, val verifier: String)

/** What the cook pasted, split into its parts. */
data class AuthorizationInput(val code: String? = null, val state: String? = null)

/** The exchange's outcome; a rejected paste is a message, not an exception. */
sealed interface ExchangeResult {
    data class Complete(val credential: ClaudeCredential) : ExchangeResult

    data class Failed(val message: String) : ExchangeResult
}

/** The Claude OAuth credential in pi's credential-store shape. */
@Serializable
data class ClaudeCredential(
    val type: String = "oauth",
    val access: String,
    val refresh: String,
    val expires: Long,
)

/**
 * The Anthropic (Claude Pro/Max) OAuth copy-code flow and its token refresh,
 * ported from pi/claude-auth.ts. The PKCE verifier never leaves the app: the
 * authorize URL carries only its hash as the state.
 */
class ClaudeAuth(
    private val http: OkHttpClient,
    private val secrets: SecretStore,
    private val tokenUrl: String = TOKEN_URL,
    private val authorizeUrl: String = AUTHORIZE_URL,
    private val now: () -> Long = System::currentTimeMillis,
) {

    fun startFlow(): ClaudeFlow {
        val verifier = base64Url(ByteArray(32).also(secureRandom::nextBytes))
        val challenge = base64Url(sha256(verifier))
        val url = authorizeUrl.toHttpUrl().newBuilder()
            .addQueryParameter("code", "true")
            .addQueryParameter("client_id", CLIENT_ID)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("redirect_uri", REDIRECT_URI)
            .addQueryParameter("scope", SCOPES)
            .addQueryParameter("code_challenge", challenge)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("state", flowState(verifier))
            .build()
            .toString()
        return ClaudeFlow(url, verifier)
    }

    suspend fun exchangeCode(input: String?, verifier: String): ExchangeResult {
        if (verifier.isEmpty()) throw AiFailure.Configuration("Missing verifier")
        val parsed = parseAuthorizationInput(input)
        val code = parsed.code?.takeIf { it.isNotEmpty() }
            ?: return ExchangeResult.Failed("Paste the code Anthropic shows after you sign in.")
        val expected = flowState(verifier)
        // A bare code has no state to check. PKCE binds the code to this flow's
        // verifier, so a code from another sign-in is refused by the endpoint.
        if (!parsed.state.isNullOrEmpty() && parsed.state != expected) {
            return ExchangeResult.Failed("The code belongs to another sign-in. Start again.")
        }
        val response = http.oauthPost(
            tokenUrl,
            "application/json",
            buildJsonObject {
                put("grant_type", "authorization_code")
                put("client_id", CLIENT_ID)
                put("code", code)
                put("state", expected)
                put("redirect_uri", REDIRECT_URI)
                put("code_verifier", verifier)
            }.toString(),
        )
        if (!response.ok) {
            return ExchangeResult.Failed(
                "Token exchange failed with status ${response.status}" +
                    if (response.text.isEmpty()) "" else ": ${response.text.take(ERROR_BODY_CHARS)}",
            )
        }
        if (response.json == null) {
            return ExchangeResult.Failed("Token exchange returned invalid JSON.")
        }
        val token = response.json.objectOrNull()
        val access = token?.string("access_token")
        val refresh = token?.string("refresh_token")
        val expiresIn = token?.seconds("expires_in")
        if (access == null || refresh == null || expiresIn == null) {
            return ExchangeResult.Failed("Token exchange response is missing tokens.")
        }
        val credential = ClaudeCredential(
            access = access,
            refresh = refresh,
            expires = now() + expiresIn * 1000 - EXPIRY_MARGIN_MS,
        )
        secrets.putClaudeCredential(AppJson.encodeToString(credential))
        return ExchangeResult.Complete(credential)
    }

    /** The token of a usable credential, refreshing it first when expired. */
    suspend fun validCredential(): ClaudeCredential = refreshLock.withLock {
        val storedJson = secrets.claudeCredential() ?: throw AiFailure.Configuration(NOT_LOGGED_IN)
        val stored = decode(storedJson)
        if (stored.expires > now()) return@withLock stored
        refreshAndStore(storedJson, stored)
    }

    /** Refreshes the stored token now, whatever its expiry, so Settings can prove the login (src/ai.rs::check_subscription_login). */
    suspend fun forceRefresh(): ClaudeCredential = refreshLock.withLock {
        val storedJson = secrets.claudeCredential() ?: throw AiFailure.Configuration(NOT_LOGGED_IN)
        refreshAndStore(storedJson, decode(storedJson))
    }

    suspend fun validAccessToken(): String = validCredential().access

    private fun decode(json: String): ClaudeCredential =
        runCatching { AppJson.decodeFromString<ClaudeCredential>(json) }.getOrNull()
            ?: throw AiFailure.Configuration(NOT_LOGGED_IN)

    private suspend fun refreshAndStore(storedJson: String, stored: ClaudeCredential): ClaudeCredential {
        val refreshed = refresh(stored)
        // The server writes a refreshed token back only over the credential the
        // run started from; a login replaced meanwhile must win.
        if (secrets.claudeCredential() == storedJson) {
            secrets.putClaudeCredential(AppJson.encodeToString(refreshed))
        }
        return refreshed
    }

    private suspend fun refresh(credential: ClaudeCredential): ClaudeCredential {
        val response = http.oauthPost(
            tokenUrl,
            "application/json",
            buildJsonObject {
                put("grant_type", "refresh_token")
                put("client_id", CLIENT_ID)
                put("refresh_token", credential.refresh)
            }.toString(),
        )
        if (!response.ok) {
            val detail = if (response.text.isEmpty()) "" else ": ${response.text.take(ERROR_BODY_CHARS)}"
            val message = "OAuth refresh failed for $CLAUDE_PI_PROVIDER: token refresh failed with status ${response.status}$detail"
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
        if (access == null || refresh == null || expiresIn == null) {
            throw AiFailure.Auth(
                "OAuth refresh failed for $CLAUDE_PI_PROVIDER: the token response was incomplete.",
            )
        }
        return ClaudeCredential(
            access = access,
            refresh = refresh,
            expires = now() + expiresIn * 1000 - EXPIRY_MARGIN_MS,
        )
    }

    private companion object {
        const val CLIENT_ID = "9d1c250a-e61b-44d9-88ed-5944d1962f5e"
        const val AUTHORIZE_URL = "https://claude.ai/oauth/authorize"
        const val TOKEN_URL = "https://platform.claude.com/v1/oauth/token"
        const val REDIRECT_URI = "https://platform.claude.com/oauth/code/callback"
        const val SCOPES =
            "org:create_api_key user:profile user:inference user:sessions:claude_code user:mcp_servers user:file_upload"
        const val CLAUDE_PI_PROVIDER = "anthropic"
        const val NOT_LOGGED_IN =
            "Pi is not logged in to Claude. Authorise Claude from the Settings page."

        /** pi-ai subtracts five minutes so a token is refreshed before it lapses. */
        const val EXPIRY_MARGIN_MS = 5 * 60 * 1000

        /** 4xx statuses that mean "try again later", not "the login was refused". */
        val REFRESH_RETRY_STATUSES = setOf(408, 425, 429)

        /** One refresh at a time: two parallel runs must not spend the same
         *  rotating refresh token, or the provider revokes the login. */
        val refreshLock = Mutex()

        val secureRandom = SecureRandom()
    }
}

/** The OAuth state of a flow: a one-way hash of the verifier, so the URL never
 *  reveals it while the stored verifier can work the state out again. */
internal fun flowState(verifier: String): String =
    base64Url(sha256("oauth-state:$verifier"))

/** Accepts what the cook pastes: "code#state", a redirect URL, a query string,
 *  or a bare code. */
internal fun parseAuthorizationInput(input: String?): AuthorizationInput {
    val value = input?.trim().orEmpty()
    if (value.isEmpty()) return AuthorizationInput()
    value.toHttpUrlOrNull()?.let { url ->
        return AuthorizationInput(url.queryParameter("code"), url.queryParameter("state"))
    }
    if (value.contains("#")) {
        return AuthorizationInput(value.substringBefore("#"), value.substringAfter("#", ""))
    }
    if (value.contains("code=")) {
        return AuthorizationInput(
            queryParameter(value, "code"),
            queryParameter(value, "state"),
        )
    }
    return AuthorizationInput(code = value)
}

private fun queryParameter(query: String, name: String): String? =
    query.split("&").firstNotNullOfOrNull { pair ->
        if (!pair.startsWith("$name=")) return@firstNotNullOfOrNull null
        val raw = pair.removePrefix("$name=")
        runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull() ?: raw
    }

private fun sha256(text: String): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

private fun base64Url(bytes: ByteArray): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

private fun JsonObject.seconds(name: String): Long? {
    val primitive = this[name] as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    val seconds = primitive.content.toDoubleOrNull() ?: return null
    if (!seconds.isFinite() || seconds < 0) return null
    return seconds.toLong()
}
