package com.reciperepository.app.media.importer

import com.reciperepository.app.media.engine.download.PinnedYtDlp
import com.reciperepository.app.media.engine.download.VideoDownloader
import com.reciperepository.app.media.engine.download.YtDlpRelease
import com.reciperepository.app.media.engine.download.YtDlpResult
import com.reciperepository.app.media.engine.download.YtDlpRunner
import com.reciperepository.app.media.engine.page.PageMetadataFetcher
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CaptionSourceTest {

    @Test
    fun metadataCallSkipsTheVideoAndMergesThePageAndYtDlpFields() = runBlocking {
        val server = MockWebServer().also { it.start() }
        val work = Files.createTempDirectory("caption-source").toFile()
        try {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """<html><head><meta property="og:title" content="Page title">""" +
                        """<meta property="og:description" content="Page description"></head></html>""",
                ),
            )
            val runner = RecordingRunner()
            val source = YtDlpCaptionSource(VideoDownloader(runner) { true }, PageMetadataFetcher())
            val warnings = mutableListOf<String>()
            val post = source.fetch(
                server.url("/reel/1").toString(),
                withCaption = true,
                needsVideo = false,
                workDir = work,
                warnings = warnings,
            )

            assertEquals(1, server.requestCount)
            assertTrue(warnings.isEmpty())
            assertEquals("Page title", post.title)
            assertEquals("YtDlp description", post.description)
            assertEquals(12L, post.durationSeconds)
            assertNull(post.video)
            assertEquals(1, runner.calls.size)
            assertTrue(runner.calls.single().contains("--skip-download"))
            assertFalse(runner.calls.single().contains("-f"))
        } finally {
            server.shutdown()
            work.deleteRecursively()
        }
    }

    @Test
    fun anUntickedCaptionSkipsThePageFetch() = runBlocking {
        val work = Files.createTempDirectory("caption-source-off").toFile()
        try {
            val runner = RecordingRunner()
            val source = YtDlpCaptionSource(
                VideoDownloader(runner) { true },
                PageMetadataFetcher(),
            )
            val post = source.fetch(
                "https://www.instagram.com/reel/AbCdEf123/",
                withCaption = false,
                needsVideo = false,
                workDir = work,
                warnings = mutableListOf(),
            )

            // Caption unticked: neither the page nor yt-dlp metadata contributes caption text.
            assertEquals("", post.title)
            assertEquals("", post.description)
            assertEquals(1, runner.calls.size)
            assertTrue(runner.calls.single().contains("--skip-download"))
        } finally {
            work.deleteRecursively()
        }
    }

    private class RecordingRunner : YtDlpRunner {
        val calls = mutableListOf<List<String>>()

        override suspend fun run(
            args: List<String>,
            workDir: File,
            onLine: (String) -> Unit,
        ): YtDlpResult {
            calls += args
            return YtDlpResult(
                0,
                """{"title":"YtDlp title","description":"YtDlp description","duration":12.4}""",
                "",
            )
        }

        override suspend fun ensurePinned(release: YtDlpRelease): String? {
            assertEquals(PinnedYtDlp, release)
            return null
        }
    }
}
