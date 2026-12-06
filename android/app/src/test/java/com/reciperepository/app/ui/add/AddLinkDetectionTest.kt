package com.reciperepository.app.ui.add

import com.reciperepository.app.domain.PromptRoute
import com.reciperepository.app.domain.routePrompt
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AddLinkDetectionTest {

    @Test
    fun chipsMatchTheServersRoutingAndRemoveTheirOwnLink(): Unit = runBlocking {
        val link = Arb.element(*LINKS.toTypedArray())
        val prompt = Arb.list(link, 0..6).map { words -> words.joinToString(" ") }
        checkAll(prompt) { text ->
            val links = detectLinks(text)
            val videos = links.filterIsInstance<DetectedLink.Video>()
            when (val route = routePrompt(text)) {
                PromptRoute.Research -> assertTrue(text, videos.isEmpty())
                is PromptRoute.Video -> assertEquals(text, listOf(route.url), videos.map { it.key })
                is PromptRoute.TooManyVideos -> assertEquals(text, route.count, videos.size)
            }
            assertEquals(links.size, links.map { it.key }.toSet().size)
            for (detected in links) {
                val once = withoutLink(text, detected)
                assertEquals(once, withoutLink(once, detected))
                assertFalse(detected.key, detectLinks(once).any { it.key == detected.key })
            }
            val stripped = links.fold(text) { current, detected -> withoutLink(current, detected) }
            assertTrue(stripped, detectLinks(stripped).isEmpty())
        }
    }

    @Test
    fun arbitraryTextNeverBreaksLinkDetectionOrRemoval(): Unit = runBlocking {
        checkAll(Arb.string(0..500)) { text ->
            for (link in detectLinks(text)) withoutLink(text, link)
        }
    }

    @Test
    fun trackedVideosAreOneChipAndPagesCarryTheirHost() {
        val prompt = "Make it vegan (https://www.instagram.com/reel/AbC123/?igsh=tracking), please\n" +
            "and https://www.instagram.com/reel/AbC123/ with https://www.example.com/ragu."

        val links = detectLinks(prompt)

        assertEquals(2, links.size)
        val video = links[0] as DetectedLink.Video
        assertEquals("https://www.instagram.com/reel/AbC123/?igsh=tracking", video.word)
        assertEquals("https://www.instagram.com/reel/AbC123/", video.key)
        assertTrue(video.reel)
        assertTrue(video.instagram)
        val page = links[1] as DetectedLink.Page
        assertEquals("https://www.example.com/ragu", page.word)
        assertEquals("example.com", page.host)

        val withoutVideo = withoutLink(prompt, video)
        assertFalse(withoutVideo.contains("instagram.com"))
        assertTrue(withoutVideo.contains("\n"))
        assertTrue(withoutVideo.contains("please"))

        val profile = detectLinks("https://www.instagram.com/somecook/").single() as DetectedLink.Page
        assertEquals("instagram.com", profile.host)
    }

    private companion object {
        val LINKS = listOf(
            "https://www.instagram.com/reel/AbC123/",
            "https://www.instagram.com/reel/AbC123/?igsh=tracking",
            "https://www.facebook.com/reel/42",
            "https://www.facebook.com/watch?v=12345&tracking=secret",
            "https://fb.watch/abc/",
            "https://www.instagram.com/p/ABC/",
            "https://example.com/miso-pasta",
            "http://www.instagram.com/reel/AbC123/",
        )
    }
}
