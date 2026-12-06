package com.reciperepository.app.ai.oauth

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.string
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.domain.AppJson
import io.kotest.property.Arb
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OAuthTest {

    private lateinit var store: SecretStore
    private var now = 1_700_000_000_000L

    @Before
    fun setUp() {
        store = TestSecrets.create(ApplicationProvider.getApplicationContext<Context>())
        now = 1_700_000_000_000L
    }

    @Test
    fun codexDeviceFlowStoresItsCredentialAndRefreshesItNearExpiry() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val firstAccess = accountJwt("acct-42")
            val secondAccess = accountJwt("acct-42")
            server.enqueue(json("""{"device_auth_id":"d1","user_code":"CODE-1","interval":5}"""))
            server.enqueue(json("""{"error":"deviceauth_authorization_pending"}""", 403))
            server.enqueue(json("""{"authorization_code":"ac1","code_verifier":"v1"}"""))
            server.enqueue(json(tokenJson(firstAccess, "refresh-1", 3600)))
            server.enqueue(json(tokenJson(secondAccess, "refresh-2", 7200)))

            val auth = codexAuth(server)
            val flow = auth.startDeviceFlow()
            assertEquals("d1", flow.deviceAuthId)
            assertEquals("CODE-1", flow.userCode)
            assertEquals("https://auth.openai.com/codex/device", flow.verificationUri)
            assertEquals(5, flow.intervalSeconds)
            assertEquals(15 * 60, flow.expiresInSeconds)

            assertEquals(PollResult.Pending, auth.pollDeviceFlow(DeviceAuth("d1", "PENDING-CODE")))
            val complete = auth.pollDeviceFlow(DeviceAuth("d1", flow.userCode))
            assertTrue(complete is PollResult.Complete)
            val credential = (complete as PollResult.Complete).credential
            assertEquals("acct-42", credential.accountId)
            assertEquals("refresh-1", credential.refresh)
            assertEquals(firstAccess, storeCredential().access)

            val start = server.takeRequest()
            assertEquals("/usercode", start.path)
            assertEquals("app_EMoamEEZ73f0CkXaXp7hrann", bodyJson(start).string("client_id"))
            server.takeRequest()
            server.takeRequest()
            val exchange = server.takeRequest()
            val exchangeForm = form(exchange.body.readUtf8())
            assertEquals("authorization_code", exchangeForm["grant_type"])
            assertEquals("https://auth.openai.com/deviceauth/callback", exchangeForm["redirect_uri"])
            assertEquals("v1", exchangeForm["code_verifier"])

            assertEquals(firstAccess, auth.validAccessToken())
            assertEquals(4, server.requestCount)

            now = credential.expires + 1
            assertEquals(secondAccess, auth.validAccessToken())
            val stored = storeCredential()
            assertEquals(secondAccess, stored.access)
            assertEquals("refresh-2", stored.refresh)
            assertEquals("refresh_token", form(server.takeRequest().body.readUtf8())["grant_type"])
        }
    }

    @Test
    fun codexRefreshNeverOverwritesALoginChangedMeanwhile() = runBlocking {
        store.putCodexCredential(
            AppJson.encodeToString(
                CodexCredential(access = "old", refresh = "old-refresh", expires = now - 1, accountId = "acct-old"),
            ),
        )
        val refreshedAccess = accountJwt("acct-old")
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    runBlocking {
                        store.putCodexCredential(
                            AppJson.encodeToString(
                                CodexCredential(
                                    access = "newer",
                                    refresh = "newer-refresh",
                                    expires = now + 999_999,
                                    accountId = "acct-new",
                                ),
                            ),
                        )
                    }
                    return json(tokenJson(refreshedAccess, "refreshed", 3600))
                }
            }
            server.start()
            assertEquals(refreshedAccess, codexAuth(server).validAccessToken())
            val stored = checkNotNull(store.codexCredential())
            assertTrue(stored.contains("newer"))
            assertFalse(stored.contains("\"refreshed\""))
        }
    }

    @Test
    fun codexConcurrentRefreshesSpendTheRefreshTokenOnce() = runBlocking {
        store.putCodexCredential(
            AppJson.encodeToString(
                CodexCredential(access = "old", refresh = "old-refresh", expires = now - 1, accountId = "acct-old"),
            ),
        )
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    // Hold the first refresh open so the second caller must wait.
                    Thread.sleep(300)
                    return json(tokenJson(accountJwt("acct-old"), "refreshed-1", 3600))
                }
            }
            server.start()
            val auth = codexAuth(server)
            val tokens = coroutineScope {
                listOf(
                    async { auth.validAccessToken() },
                    async { auth.validAccessToken() },
                ).awaitAll()
            }
            assertEquals(1, tokens.toSet().size)
            assertEquals(1, server.requestCount)
            assertEquals("refreshed-1", storeCredential().refresh)
        }
    }

    @Test
    fun claudeCopyCodeFlowExchangesRefreshesAndPersists() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json("""{"access_token":"sk-ant-oat-1","refresh_token":"refresh-1","expires_in":3600}"""))
            server.enqueue(json("""{"access_token":"sk-ant-oat-2","refresh_token":"refresh-2","expires_in":3600}"""))
            server.start()
            val auth = claudeAuth(server)
            val flow = auth.startFlow()
            val url = flow.url.toHttpUrl()
            assertEquals("https://claude.ai/oauth/authorize", flow.url.substringBefore('?'))
            assertEquals("true", url.queryParameter("code"))
            assertEquals("S256", url.queryParameter("code_challenge_method"))
            assertEquals("https://platform.claude.com/oauth/code/callback", url.queryParameter("redirect_uri"))
            assertEquals(flowState(flow.verifier), url.queryParameter("state"))
            assertEquals(base64Url(sha256(flow.verifier)), url.queryParameter("code_challenge"))
            assertFalse(flow.url.contains(flow.verifier))
            assertNotEquals(flow.verifier, auth.startFlow().verifier)

            assertTrue(auth.exchangeCode("abc#other", flow.verifier) is ExchangeResult.Failed)
            assertEquals(0, server.requestCount)

            val complete = auth.exchangeCode("abc#${flowState(flow.verifier)}", flow.verifier)
            assertTrue(complete is ExchangeResult.Complete)
            val credential = (complete as ExchangeResult.Complete).credential
            assertEquals("sk-ant-oat-1", credential.access)
            assertEquals("refresh-1", credential.refresh)
            assertEquals(now + 3600_000 - 5 * 60_000, credential.expires)
            assertEquals("sk-ant-oat-1", checkNotNull(store.claudeCredential()).let {
                AppJson.decodeFromString<ClaudeCredential>(it).access
            })

            val exchange = server.takeRequest()
            val body = bodyJson(exchange)
            assertEquals("abc", body.string("code"))
            assertEquals(flowState(flow.verifier), body.string("state"))
            assertEquals(flow.verifier, body.string("code_verifier"))

            now = credential.expires + 1
            assertEquals("sk-ant-oat-2", auth.validAccessToken())
            val stored = AppJson.decodeFromString<ClaudeCredential>(checkNotNull(store.claudeCredential()))
            assertEquals("sk-ant-oat-2", stored.access)
            assertEquals("refresh-2", stored.refresh)

            // A login replaced while a refresh is in flight must win.
            val replacement = AppJson.encodeToString(
                ClaudeCredential(access = "newer", refresh = "newer-refresh", expires = now + 999_999),
            )
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    runBlocking { store.putClaudeCredential(replacement) }
                    return json("""{"access_token":"sk-ant-oat-3","refresh_token":"refresh-3","expires_in":3600}""")
                }
            }
            now = stored.expires + 1
            assertEquals("sk-ant-oat-3", auth.validAccessToken())
            assertEquals(replacement, store.claudeCredential())
        }
    }

    @Test
    fun refreshStatusesDistinguishAFailedRefreshFromARefusedLogin() = runBlocking {
        store.putCodexCredential(
            AppJson.encodeToString(
                CodexCredential(access = "old", refresh = "codex-refresh", expires = now - 1, accountId = "acct-1"),
            ),
        )
        store.putClaudeCredential(
            AppJson.encodeToString(ClaudeCredential(access = "old", refresh = "claude-refresh", expires = now - 1)),
        )
        MockWebServer().use { server ->
            server.start()

            server.enqueue(json("""{"error":"rate_limited"}""", 429))
            val codexLimited = assertThrows(AiFailure.Worker::class.java) {
                runBlocking { codexAuth(server).forceRefresh() }
            }
            assertTrue(codexLimited.retryable)

            server.enqueue(json("""{"error":"invalid_grant"}""", 400))
            val codexRefused = assertThrows(AiFailure.Auth::class.java) {
                runBlocking { codexAuth(server).forceRefresh() }
            }
            assertFalse(codexRefused.retryable)

            server.enqueue(json("""{"error":"rate_limited"}""", 429))
            val claudeLimited = assertThrows(AiFailure.Worker::class.java) {
                runBlocking { claudeAuth(server).forceRefresh() }
            }
            assertTrue(claudeLimited.retryable)

            server.enqueue(json("""{"error":"invalid_grant"}""", 400))
            val claudeRefused = assertThrows(AiFailure.Auth::class.java) {
                runBlocking { claudeAuth(server).forceRefresh() }
            }
            assertFalse(claudeRefused.retryable)
            assertEquals(4, server.requestCount)
        }
    }

    @Test
    fun authorizationInputIsParsedDefensively() = runBlocking {
        assertEquals(AuthorizationInput("abc", "xyz"), parseAuthorizationInput(" abc#xyz "))
        assertEquals(
            AuthorizationInput("abc", "xyz"),
            parseAuthorizationInput("https://platform.claude.com/oauth/code/callback?code=abc&state=xyz"),
        )
        assertEquals(AuthorizationInput(code = "abc"), parseAuthorizationInput("abc"))
        assertEquals(AuthorizationInput(), parseAuthorizationInput(""))
        assertEquals(AuthorizationInput(code = "a b", state = "s"), parseAuthorizationInput("code=a+b&state=s"))

        checkAll(Arb.string(0..300)) { input ->
            parseAuthorizationInput(input)
        }
        Unit
    }

    private fun codexAuth(server: MockWebServer) = CodexAuth(
        http = OkHttpClient(),
        secrets = store,
        tokenUrl = server.url("/token").toString(),
        userCodeUrl = server.url("/usercode").toString(),
        deviceTokenUrl = server.url("/device-token").toString(),
        now = { now },
    )

    private fun claudeAuth(server: MockWebServer) = ClaudeAuth(
        http = OkHttpClient(),
        secrets = store,
        tokenUrl = server.url("/token").toString(),
        now = { now },
    )

    private fun storeCredential(): CodexCredential =
        AppJson.decodeFromString(checkNotNull(store.codexCredential()))

    private fun accountJwt(accountId: String): String {
        val header = base64Url("""{"alg":"none"}""".toByteArray(Charsets.UTF_8))
        val payload = base64Url(
            """{"https://api.openai.com/auth":{"chatgpt_account_id":"$accountId"}}""".toByteArray(Charsets.UTF_8),
        )
        return "$header.$payload.signature"
    }

    private fun bodyJson(request: RecordedRequest): JsonObject =
        checkNotNull(Json.parseToJsonElement(request.body.readUtf8()) as? JsonObject)

    private fun tokenJson(access: String, refresh: String, expiresIn: Int): String =
        """{"access_token":"$access","refresh_token":"$refresh","expires_in":$expiresIn}"""

    private fun json(body: String, status: Int = 200): MockResponse = MockResponse()
        .setResponseCode(status)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private fun form(body: String): Map<String, String> =
        body.split("&").filter { it.contains('=') }.associate { pair ->
            val name = pair.substringBefore('=')
            name to URLDecoder.decode(pair.substringAfter('='), "UTF-8")
        }

    private fun base64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun sha256(text: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
}
