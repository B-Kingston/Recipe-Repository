package com.reciperepository.app.media.engine.page

import io.kotest.property.Arb
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageHtmlTest {

    @Test
    fun readsMetadataAndDecodesEntitiesOnce() {
        val html = "<TITLE>Reel &amp;amp; more</TITLE>" +
            "<meta name=\"description\" content=\"A&amp;B\">" +
            "<META Property='og:title' content='Recipe video'>"
        val page = PageHtml(html)
        assertEquals("A&amp;B", page.meta("description"))
        assertEquals("Recipe video", page.meta("og:title"))
        assertNull(page.meta("og:description"))
        assertEquals("Reel &amp; more", page.title())

        assertEquals(
            "jalapeño ’ 15 minutes",
            decodeEntities("jalape&#xf1;o &#x2019; 15&#32;minutes"),
        )
        assertEquals("&lt;b&gt;", decodeEntities("&amp;lt;b&amp;gt;"))
        assertEquals("Fish & chips", decodeEntities("Fish &amp; chips"))
        assertEquals(
            "Salt & pepper &unknown; &#; &#xZZ; &",
            decodeEntities("Salt & pepper &unknown; &#; &#xZZ; &"),
        )
        assertEquals("\"hi\" 'yo'", decodeEntities("&quot;hi&quot; &#39;yo&#39;"))
    }

    @Test
    fun keepsTheAccountAndDropsTheCaptionFromAPageTitle() {
        assertEquals(
            "Cook on Instagram",
            accountTitle("Cook on Instagram: “Pasta night tonight”", "Pasta night tonight, so good"),
        )
        assertEquals(
            "Aunt Mary",
            accountTitle("Aunt Mary: \"Pasta night\"", "Pasta night tonight"),
        )
        assertEquals(
            "Aunt Mary: \"Pasta night\"",
            accountTitle("Aunt Mary: \"Pasta night\"", "Something entirely different"),
        )
        assertEquals("Crispy rice", accountTitle("Crispy rice", "Crispy rice"))
        assertEquals("", accountTitle("   ", ""))

        val cut = boundedText("x".repeat(20_001))
        assertEquals(20_001, cut.length)
        assertTrue(cut.endsWith("…"))
        assertEquals("short", boundedText(" short "))
    }

    @Test
    fun parserNeverThrowsOnArbitraryText() {
        runBlocking {
            checkAll(Arb.string(0..200), Arb.string(0..40)) { value, wanted ->
                val stripped = stripTags(value)
                assertFalse(stripped.contains('<'))
                val decoded = decodeEntities(value)
                assertTrue(decoded.count { it == '&' } <= value.count { it == '&' })
                if (!value.contains('&')) assertEquals(value, decoded)
                htmlAttribute(value, wanted)
                PageHtml(value).title()
                PageHtml(value).meta(wanted)
                accountTitle(value, wanted)
            }
        }
    }

    @Test
    fun fetchesOpenGraphMetadataOverHttp() = runTest {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    "<html><head><title>Page title</title>" +
                        "<meta property=\"og:title\" content=\"Recipe &amp; more\">" +
                        "<meta name=\"description\" content=\"A caption\">" +
                        "</head></html>",
                ),
            )
            val metadata = PageMetadataFetcher().fetch(server.url("/post").toString())
            assertEquals("Recipe & more", metadata.title)
            assertEquals("A caption", metadata.description)
            val request = server.takeRequest(5, TimeUnit.SECONDS)
            assertEquals(
                "Recipe Repository/1.0 (recipe video importer)",
                request?.getHeader("User-Agent"),
            )
        }
    }

    @Test
    fun failedFetchYieldsEmptyMetadata() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404))
            assertEquals(PageMetadata.EMPTY, PageMetadataFetcher().fetch(server.url("/gone").toString()))

            server.enqueue(MockResponse().setBody("x".repeat((4 * 1024 * 1024) + 1)))
            assertEquals(PageMetadata.EMPTY, PageMetadataFetcher().fetch(server.url("/huge").toString()))

            // A redirect that leaves https social hosts is not followed.
            val before = server.requestCount
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "http://www.instagram.com/p/x"))
            assertEquals(PageMetadata.EMPTY, PageMetadataFetcher().fetch(server.url("/redirect").toString()))
            assertEquals(before + 1, server.requestCount)
        }
    }
}
