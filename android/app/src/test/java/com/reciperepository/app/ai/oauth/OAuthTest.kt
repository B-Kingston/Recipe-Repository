package com.reciperepository.app.ai.oauth

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.ai.string
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.domain.AppJson
import io.kotest.property.Arb
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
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
            server.enqueue(json("""{"device_auth_id":"d1","user_code":"CODE-1","interval":5}"""))
            server.enqueue(json("""{"error":"deviceauth_authorization_pending"}""", 403))
            server.enqueue(json("""{"authorization_code":"ac1","code_verifier":"v1"}"""))
            server.enqueue(json(tokenJson(accountJwt("acct-42"), "refresh-1", 3600)))
            server.enqueue(json(tokenJson(accountJwt("acct-42"), "refresh-2", 7200)))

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
            assertEquals("access-1", storeCredential().access)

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

            assertEquals("access-1", auth.validAccessToken())
            assertEquals(4, server.requestCount)

            now = credential.expires + 1
            assertEquals("access-2", auth.validAccessToken())
            val stored = storeCredential()
            assertEquals("access-2", stored.access)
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
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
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
                    return json(tokenJson(accountJwt("acct-old"), "refreshed", 3600))
                }
            }
            server.start()
            assertEquals("refreshed-access", codexAuth(server).validAccessToken())
            val stored = checkNotNull(store.codexCredential())
            assertTrue(stored.contains("newer"))
            assertFalse(stored.contains("\"refreshed\""))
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
