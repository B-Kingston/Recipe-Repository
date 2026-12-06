package com.reciperepository.app.media.engine.download

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoDownloaderTest {

    @Test
    fun progressiveDownloadCarriesMetadataAndItsOwnAudio() = runTest {
        val work = tempDir()
        try {
            val runner = FakeRunner { args, dir ->
                if (formatOf(args).startsWith("b[")) {
                    File(dir, "video.mp4").writeBytes(byteArrayOf(1, 2, 3))
                    YtDlpResult(0, """{"title":"Pasta","description":"A post","duration":12.4}""", "")
                } else {
                    YtDlpResult(1, "", "unexpected call")
                }
            }
            val warnings = mutableListOf<String>()
            val result = VideoDownloader(runner).fetch("https://www.instagram.com/p/x/", work, warnings)

            assertEquals("video.mp4", result.video?.name)
            assertNull(result.audio)
            assertEquals(result.video, result.audioSource)
            assertEquals(12L, result.durationSeconds)
            assertTrue((result.metadataJson ?: error("metadata should be present")).contains("Pasta"))
            assertEquals(1, runner.calls.size)
            assertTrue(warnings.isEmpty())
            val args = runner.calls.single()
            assertEquals("60M", valueOf(args, "--max-filesize"))
            assertFalse(valueOf(args, "-f").contains("+"))
            assertFalse(args.contains("--merge-output-format"))
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun separateStreamsAreFetchedWithoutMerging() = runTest {
        val work = tempDir()
        try {
            val runner = FakeRunner { args, dir ->
                when {
                    args.contains("--skip-download") ->
                        YtDlpResult(0, """{"duration":30}""", "")
                    formatOf(args).startsWith("ba") -> {
                        File(dir, "audio.m4a").writeBytes(byteArrayOf(4, 5, 6))
                        YtDlpResult(0, "", "")
                    }
                    formatOf(args).startsWith("bv") -> {
                        File(dir, "video.webm").writeBytes(byteArrayOf(7, 8, 9))
                        YtDlpResult(0, """{"duration":30}""", "")
                    }
                    else -> YtDlpResult(1, "", "no progressive stream")
                }
            }
            val result = VideoDownloader(runner).fetch("https://www.facebook.com/reel/1", work, mutableListOf())

            assertEquals("video.webm", result.video?.name)
            assertEquals("audio.m4a", result.audio?.name)
            assertEquals(result.audio, result.audioSource)
            assertEquals(30L, result.durationSeconds)
            assertEquals(3, runner.calls.size)
            assertTrue(runner.calls.all { !valueOf(it, "-f").contains("+") })
            assertTrue(runner.calls.last().any { it.endsWith("audio.%(ext)s") })
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun aFailedDownloadKeepsWhateverMetadataArrived() = runTest {
        val work = tempDir()
        try {
            val runner = FakeRunner { args, _ ->
                if (args.contains("--skip-download")) {
                    YtDlpResult(0, """{"title":"Caption only","duration":8}""", "")
                } else {
                    YtDlpResult(1, "", "blocked")
                }
            }
            val warnings = mutableListOf<String>()
            val result = VideoDownloader(runner).fetch("https://www.instagram.com/p/x/", work, warnings)

            assertNull(result.video)
            assertNull(result.audio)
            assertEquals(8L, result.durationSeconds)
            assertEquals(listOf("The downloader returned no usable video file."), warnings)

            // Without any metadata the server's combined warning is used.
            val empty = FakeRunner { _, _ -> YtDlpResult(1, "", "blocked") }
            val emptyWarnings = mutableListOf<String>()
            VideoDownloader(empty).fetch("https://www.instagram.com/p/x/", work, emptyWarnings)
            assertTrue(emptyWarnings.any { it.startsWith("Video download failed; continuing with available text:") })
            assertTrue(emptyWarnings.any { it.startsWith("Video metadata lookup failed:") })
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun aFileOverTheDownloadBudgetIsRejected() = runTest {
        val work = tempDir()
        try {
            val runner = FakeRunner { args, dir ->
                if (formatOf(args).startsWith("b[")) {
                    RandomAccessFile(File(dir, "video.mp4"), "rw").use {
                        it.setLength(61L * 1024 * 1024)
                    }
                    YtDlpResult(0, """{"duration":20}""", "")
                } else {
                    YtDlpResult(0, "", "")
                }
            }
            val warnings = mutableListOf<String>()
            val result = VideoDownloader(runner).fetch("https://www.instagram.com/p/x/", work, warnings)
            assertNull(result.video)
            assertTrue(warnings.any { it.contains("over the 60 MiB safety budget") })
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun updateIsDelegatedToTheRunner() = runTest {
        val runner = FakeRunner { _, _ -> YtDlpResult(0, "", "") }
        VideoDownloader(runner).updateYtDlp()
        assertTrue(runner.updated)
    }

    private fun valueOf(args: List<String>, option: String): String =
        args[args.indexOf(option) + 1]

    private fun formatOf(args: List<String>): String = valueOf(args, "-f")

    private fun tempDir(): File = Files.createTempDirectory("video-downloader-test").toFile()

    private class FakeRunner(
        private val handler: (List<String>, File) -> YtDlpResult,
    ) : YtDlpRunner {
        val calls = mutableListOf<List<String>>()
        var updated = false

        override suspend fun run(args: List<String>, workDir: File, onLine: (String) -> Unit): YtDlpResult {
            calls += args
            return handler(args, workDir)
        }

        override suspend fun update() {
            updated = true
        }
    }
}
