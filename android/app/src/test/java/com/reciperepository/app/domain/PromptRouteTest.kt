package com.reciperepository.app.domain

import io.kotest.property.Arb
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptRouteTest {

    @Test
    fun promptsRouteTheReferenceCases() {
        assertEquals(
            PromptRoute.Video("https://www.instagram.com/reel/AbC123/", "make it vegan please"),
            routePrompt("make it vegan https://www.instagram.com/reel/AbC123/, please"),
        )
        assertEquals(
            PromptRoute.Video("https://www.facebook.com/reel/42", ""),
            routePrompt("https://www.facebook.com/reel/42"),
        )
        // Other links stay in the notes for the recipe model, line breaks kept.
        assertEquals(
            PromptRoute.Video(
                "https://www.instagram.com/reel/AbC123/",
                "Like this, but vegetarian\nSauce from https://example.com/miso-pasta",
            ),
            routePrompt(
                "Like this, but vegetarian (https://www.instagram.com/reel/AbC123/)\n\nSauce from https://example.com/miso-pasta",
            ),
        )
        assertEquals(
            PromptRoute.Video("https://www.instagram.com/reel/AbC123/", "and again"),
            routePrompt("https://www.instagram.com/reel/AbC123/ and again https://www.instagram.com/reel/AbC123/"),
        )
        // Rust's lines() does not split at a lone carriage return; it is word spacing.
        assertEquals(
            PromptRoute.Video("https://www.instagram.com/reel/AbC123/", "a b"),
            routePrompt("a\rb https://www.instagram.com/reel/AbC123/"),
        )

        assertEquals(PromptRoute.Research, routePrompt("spicy miso mushroom pasta"))
        assertEquals(
            PromptRoute.Research,
            routePrompt("https://example.com/miso-pasta and https://example.org/ragu"),
        )
        assertEquals(PromptRoute.Research, routePrompt("https://www.instagram.com/somecook/"))
        assertEquals(PromptRoute.Research, routePrompt("http://www.instagram.com/reel/AbC123/"))
        assertEquals(
            PromptRoute.TooManyVideos(2),
            routePrompt("https://www.instagram.com/reel/AbC123/ https://www.facebook.com/reel/42"),
        )
    }

    @Test
    fun socialUrlsAreCanonicalizedAndUnsafeOnesRefused() {
        for (url in listOf(
            "https://www.facebook.com/reel/123",
            "https://www.instagram.com/p/ABC/",
            "https://www.instagram.com/reel/ABC/",
            "https://fb.watch/abc/",
        )) {
            assertTrue(url, canonicalSocialUrl(url).isSuccess)
        }
        for (url in listOf(
            "https://example.com/reel/123",
            "http://www.instagram.com/p/ABC/",
            "https://www.instagram.com/p/" + "a".repeat(MAX_IMPORT_URL_CHARS),
            "not a url",
        )) {
            assertTrue(url, canonicalSocialUrl(url).isFailure)
        }
        assertEquals(
            "https://www.instagram.com/p/ABC/",
            canonicalSocialUrl("https://www.instagram.com/p/ABC/?img_index=1#comments").getOrThrow(),
        )
        assertEquals(
            "https://www.facebook.com/watch/?v=12345",
            canonicalSocialUrl("https://www.facebook.com/watch/?v=12345&tracking=secret").getOrThrow(),
        )
        assertEquals(
            "https://www.facebook.com/watch/",
            canonicalSocialUrl("https://www.facebook.com/watch/?v=../secret").getOrThrow(),
        )
        // WHATWG parsing, as the url crate does it: the default port disappears, dot
        // segments resolve before the path check, non-ASCII is percent-encoded, and a
        // trailing-dot host stays.
        assertEquals(
            "https://www.instagram.com/p/ABC/",
            canonicalSocialUrl("https://www.instagram.com:443/p/ABC/").getOrThrow(),
        )
        assertEquals(
            "https://www.instagram.com/p/ABC/",
            canonicalSocialUrl("https://www.instagram.com/reel/../p/ABC/").getOrThrow(),
        )
        assertEquals(
            "https://www.instagram.com/p/%C3%BC/",
            canonicalSocialUrl("https://www.instagram.com/p/ü/").getOrThrow(),
        )
        assertEquals(
            "https://www.instagram.com./p/ABC/",
            canonicalSocialUrl("https://www.instagram.com./p/ABC/").getOrThrow(),
        )
        assertEquals(
            "https://www.facebook.com/watch/?v=Abc",
            canonicalSocialUrl("https://www.facebook.com/watch/?v=%41bc").getOrThrow(),
        )
        assertTrue(canonicalSocialUrl("https://user:pass@www.instagram.com/p/ABC/").isFailure)
        assertTrue(canonicalSocialUrl("https://www.instagram.com:8443/p/ABC/").isFailure)
        assertTrue(canonicalSocialUrl("https://fb.watch/").isFailure)
        assertTrue(canonicalSocialUrl("ftp://www.instagram.com/p/ABC/").isFailure)
    }

    @Test
    fun routingAndCanonicalizationNeverThrowOnArbitraryText() {
        runBlocking {
            checkAll(Arb.string()) { text ->
                routePrompt(text)
                val result = canonicalSocialUrl(text)
                result.fold(
                    onSuccess = { url ->
                        assertTrue(url, url.startsWith("https://"))
                        val parsed = url.toHttpUrlOrNull()
                        assertTrue(url, parsed != null && parsed.scheme == "https")
                        assertTrue(url, parsed != null && isSafeSocialUrl(parsed))
                    },
                    onFailure = {},
                )
            }
        }
    }
}
