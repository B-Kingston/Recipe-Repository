package com.reciperepository.app.ai.search

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.long
import com.reciperepository.app.ai.string
import io.kotest.property.Arb
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WebSearchTest {

    @Test
    fun searchesThroughEachProvider() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                jsonResponse(
                    """{"web":{"results":[
                        {"title":"Dal <strong>tadka</strong>","url":"https://example.com/dal","description":"Temper the <strong>spices</strong> &amp; pour.","extra_snippets":["Use ghee."]},
                        {"title":"No link","url":"ftp://example.com"}
                    ]}}""",
                ),
            )
            server.enqueue(
                jsonResponse(
                    """{"results":[
                        {"title":"Paneer","url":"https://example.com/paneer","highlights":["Press for 20 minutes.","Salt the whey."]},
                        {"title":"","url":"https://example.com/text-only","text":"Full text."}
                    ]}""",
                ),
            )
            server.enqueue(
                jsonResponse(
                    """{"results":[{"title":"Ghee","url":"https://example.com/ghee","content":"${"x".repeat(900)}"}]}""",
                ),
            )
            server.start()
            val search = WebSearch(OkHttpClient(), baseUrls(server))

            val brave = search.search(WebSearchConfig("brave", "brave-key"), "dal tadka")
            assertEquals(
                listOf(SearchResult("Dal tadka", "https://example.com/dal", "Temper the spices & pour. … Use ghee.")),
                brave,
            )
            val braveRequest = server.takeRequest()
            assertEquals("/brave/res/v1/web/search", braveRequest.requestUrl?.encodedPath)
            assertEquals("dal tadka", braveRequest.requestUrl?.queryParameter("q"))
            assertEquals("6", braveRequest.requestUrl?.queryParameter("count"))
            assertEquals("true", braveRequest.requestUrl?.queryParameter("extra_snippets"))
            assertEquals("brave-key", braveRequest.getHeader("X-Subscription-Token"))

            val exa = search.search(WebSearchConfig("exa", "exa-key"), "pressing paneer")
            assertEquals(
                listOf(
                    SearchResult("Paneer", "https://example.com/paneer", "Press for 20 minutes. … Salt the whey."),
                    SearchResult("https://example.com/text-only", "https://example.com/text-only", "Full text."),
                ),
                exa,
            )
            val exaRequest = server.takeRequest()
            assertEquals("/exa/search", exaRequest.path)
            assertEquals("exa-key", exaRequest.getHeader("x-api-key"))
            val exaBody = bodyOf(exaRequest)
            assertEquals("pressing paneer", exaBody.string("query"))
            assertEquals(6L, exaBody.long("numResults"))

            val tavily = search.search(WebSearchConfig("tavily", "tvly-key"), "ghee smoke point")
            assertEquals(701, tavily.single().snippet.length)
            assertTrue(tavily.single().snippet.endsWith("…"))
            val tavilyRequest = server.takeRequest()
            assertEquals("/tavily/search", tavilyRequest.path)
            assertEquals("Bearer tvly-key", tavilyRequest.getHeader("Authorization"))
            assertEquals("ghee smoke point", bodyOf(tavilyRequest).string("query"))
        }
    }

    @Test
    fun searchFailuresNameTheProviderAndNeverTheKey() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val search = WebSearch(OkHttpClient(), baseUrls(server))

            server.enqueue(jsonResponse("""{"error":"nope"}""", 401))
            try {
                search.search(WebSearchConfig("exa", "exa-key"), "q")
                fail("a rejected key was accepted")
            } catch (e: AiFailure.Worker) {
                // A refused search key is not a refused model login.
                assertFalse(e.retryable)
                assertTrue(e.message.orEmpty().contains("Exa rejected the search API key."))
            }

            server.enqueue(jsonResponse("""{"error":"nope"}""", 500))
            try {
                search.search(WebSearchConfig("tavily", "tvly-key"), "q")
                fail("a failed search was accepted")
            } catch (e: AiFailure.Worker) {
                assertFalse(e.message.orEmpty().contains("Exa rejected"))
                assertTrue(e.message.orEmpty().contains("HTTP 500"))
            }

            try {
                search.search(WebSearchConfig("brave", "key with spaces"), "q")
                fail("an impossible key was sent")
            } catch (e: AiFailure.Worker) {
                assertFalse(e.retryable)
                assertTrue(e.message.orEmpty().contains("cannot use the saved search key"))
            }
            assertEquals(2, server.requestCount)

            server.enqueue(MockResponse().setResponseCode(200).setBody("<html>"))
            try {
                search.search(WebSearchConfig("brave", "key-SECRET"), "q")
                fail("HTML was read as results")
            } catch (e: AiFailure.Output) {
                assertTrue(e.message.orEmpty().contains("not JSON"))
                assertFalse(e.message.orEmpty().contains("SECRET"))
            }

            server.enqueue(jsonResponse("null"))
            assertEquals(emptyList<SearchResult>(), search.search(WebSearchConfig("brave", "k"), "q"))

            assertEquals(
                "Web results for \"ghee\":\n\n1. Ghee\nhttps://example.com\nClarified butter.",
                formatSearchResults(
                    "ghee",
                    listOf(SearchResult("Ghee", "https://example.com", "Clarified butter.")),
                ),
            )
            assertEquals("No web results for \"q\".", formatSearchResults("q", emptyList()))
        }

        MockWebServer().use { server ->
            server.start()
            val search = WebSearch(OkHttpClient(), baseUrls(server))
            // A body that drops mid-read is a transport failure, not a reply
            // that fails to parse.
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """{"web":{"results":[{"title":"x","url":"https://example.com","description":"${"x".repeat(1000)}"}]}}""",
                    )
                    .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
            )
            try {
                search.search(WebSearchConfig("brave", "k"), "q")
                fail("a dropped response body was accepted")
            } catch (e: AiFailure.Worker) {
                val message = e.message.orEmpty()
                assertTrue("unexpected message: $message", message.contains("Brave Search could not be reached"))
                assertFalse("a dropped body must not read as malformed JSON: $message", message.contains("not JSON"))
            }

            server.shutdown()
            try {
                search.search(WebSearchConfig("brave", "k"), "q")
                fail("an unreachable provider was accepted")
            } catch (e: AiFailure.Worker) {
                assertTrue(e.message.orEmpty().contains("Brave Search could not be reached"))
            }
        }

        val config = webSearchConfig(buildJsonObject { put("provider", " exa "); put("apiKey", " k ") })
        assertEquals(WebSearchConfig("exa", "k"), config)
        assertNull(webSearchConfig(buildJsonObject { put("provider", "bing"); put("apiKey", "k") }))
        assertNull(webSearchConfig(null))
    }

    @Test
    fun textAndUrlTransformsAreSafeOnArbitraryInput() = runBlocking {
        assertEquals("Tags &lt;b&gt;", plain("Tags &amp;lt;b&amp;gt;"))
        assertEquals("Write <b> for bold & \"more\"", plain("Write &lt;b&gt; for bold &amp; &quot;more&quot;"))

        checkAll(Arb.string(0..400)) { text ->
            val cleaned = plain(text)
            assertTrue("plain grew the text", cleaned.length <= text.length)
            val url = normalizeSourceUrl(text)
            if (url != null) {
                assertTrue(url.startsWith("http://") || url.startsWith("https://"))
                assertFalse(url.contains("#"))
                assertEquals(url, normalizeSourceUrl(url))
            }
        }

        val providers = Arb.string(0..12)
        val keys = Arb.string(0..20)
        checkAll(providers, keys) { provider, key ->
            val config = webSearchConfig(buildJsonObject { put("provider", provider); put("apiKey", key) })
            val known = provider.trim() in setOf("brave", "exa", "tavily")
            val hasKey = key.trim().isNotEmpty()
            assertEquals(known && hasKey, config != null)
        }
        Unit
    }

    @Test
    fun hostedSearchCompletionAndSourcesMatchTheProviderShapes() {
        assertTrue(webSearchCompleted(jsonObject("""{"type":"web_search_call","status":"completed"}""")))
        assertTrue(webSearchCompleted(jsonObject("""{"type":"web_search_call","action":"search"}""")))
        assertFalse(webSearchCompleted(jsonObject("""{"type":"web_search_call","status":"in_progress","action":{"type":"search"}}""")))
        assertEquals(1, actionSources(jsonObject("""{"type":"web_search_call","action":{"sources":[{"url":"https://example.com"}]}}""")).size)

        assertEquals("https://example.com/recipe", normalizeSourceUrl("https://example.com/recipe/#step-1"))
        assertEquals("https://example.com/", normalizeSourceUrl("https://example.com/"))
        assertNull(normalizeSourceUrl("ftp://example.com/recipe"))

        val collector = SourceCollector()
        collector.collectResponsesItem(
            jsonObject(
                """{"type":"message","content":[{"type":"output_text","annotations":[{"type":"url_citation","url":"https://example.com/a","title":"A"},{"type":"url_citation","url":"https://example.com/a","title":""}]}]}""",
            ),
        )
        assertEquals(mapOf("https://example.com/a" to "A"), collector.citations())
    }

    @Test
    fun aSearchIsCancelledWithItsCoroutineAndClosesTheConnection() = runBlocking {
        // MockWebServer's NO_RESPONSE keeps the socket open but exposes no
        // closure signal, so a bare listener stands in: it reads the request,
        // never answers, and reports EOF when the cancelled call hangs up.
        ServerSocket(0).use { listener ->
            val requestSeen = CountDownLatch(1)
            val connectionClosed = CountDownLatch(1)
            val worker = thread(name = "never-answering-search") {
                listener.accept().use { client ->
                    val input = client.getInputStream()
                    val request = StringBuilder()
                    val buffer = ByteArray(1024)
                    while (!request.contains("\r\n\r\n")) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        request.append(String(buffer, 0, read, Charsets.ISO_8859_1))
                    }
                    requestSeen.countDown()
                    try {
                        while (input.read(buffer) >= 0) {
                            // Hold the response until the client gives up.
                        }
                    } catch (_: IOException) {
                    }
                    connectionClosed.countDown()
                }
            }
            try {
                val search = WebSearch(
                    OkHttpClient(),
                    mapOf("brave" to "http://127.0.0.1:${listener.localPort}"),
                )
                val startedAt = System.nanoTime()
                val call = launch(Dispatchers.IO) {
                    search.search(WebSearchConfig("brave", "brave-key"), "q")
                }
                assertTrue("the server never saw the request", requestSeen.await(5, TimeUnit.SECONDS))
                delay(100)
                call.cancelAndJoin()
                val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
                assertTrue("cancelling took $elapsedMs ms", elapsedMs < 5_000)
                assertTrue(
                    "the server never saw the connection close",
                    connectionClosed.await(5, TimeUnit.SECONDS),
                )
            } finally {
                listener.close()
                worker.join(5_000)
            }
        }
    }

    private fun baseUrls(server: MockWebServer): Map<String, String> = mapOf(
        "brave" to server.url("/brave").toString().trimEnd('/'),
        "exa" to server.url("/exa").toString().trimEnd('/'),
        "tavily" to server.url("/tavily").toString().trimEnd('/'),
    )

    private fun bodyOf(request: okhttp3.mockwebserver.RecordedRequest): JsonObject =
        checkNotNull(Json.parseToJsonElement(request.body.readUtf8()) as? JsonObject)

    private fun jsonObject(json: String): JsonObject = checkNotNull(Json.parseToJsonElement(json) as? JsonObject)

    private fun jsonResponse(body: String, status: Int = 200): MockResponse = MockResponse()
        .setResponseCode(status)
        .setHeader("Content-Type", "application/json")
        .setBody(body)
}
