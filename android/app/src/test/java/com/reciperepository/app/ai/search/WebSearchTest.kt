package com.reciperepository.app.ai.search

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.array
import com.reciperepository.app.ai.long
import com.reciperepository.app.ai.obj
import com.reciperepository.app.ai.string
import io.kotest.property.Arb
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
            } catch (e: AiFailure.Auth) {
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
            } catch (e: AiFailure.Auth) {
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
    fun hostedSearchPayloadsMatchTheProviderShapes() {
        val original = buildJsonObject {
            put("model", "m")
            put("tools", buildJsonArray {
                add(buildJsonObject { put("type", "function"); put("name", "old") })
            })
        }
        assertEquals(
            """[{"type":"web_search","search_context_size":"high"}]""",
            nativeSearchPayload(original).array("tools")?.toString(),
        )
        assertEquals("""{"type":"web_search"}""", nativeSearchPayload(original).obj("tool_choice").toString())
        assertTrue(nativeSearchPayload(original)["tool_choice"] is JsonObject)
        assertNull(optionalSearchPayload(original)["tool_choice"])
        assertEquals(1, original.array("tools")?.size)

        val chat = responsesSearchPayload(original)
        assertEquals(
            listOf("function", "web_search"),
            chat.array("tools").orEmpty().filterIsInstance<JsonObject>().map { it.string("type") },
        )
        assertEquals("medium", chat.array("tools").orEmpty().filterIsInstance<JsonObject>().last().string("search_context_size"))
        val anthropicTools = anthropicSearchPayload(original, 5).array("tools").orEmpty().filterIsInstance<JsonObject>()
        assertEquals("web_search_20250305", anthropicTools.last().string("type"))
        assertEquals(5L, anthropicTools.last().long("max_uses"))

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
