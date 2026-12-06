package com.reciperepository.app.media.engine.download

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlinx.coroutines.delay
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
            val result = VideoDownloader(runner) { true }
                .fetch("https://www.instagram.com/p/x/", work, warnings)

            assertEquals("video.mp4", result.video?.name)
            assertNull(result.audio)
            assertEquals(result.video, result.audioSource)
            assertEquals(12L, result.durationSeconds)
            assertTrue((result.metadataJson ?: error("metadata should be present")).contains("Pasta"))
            assertEquals(1, runner.calls.size)
            assertEquals(1, runner.pinCalls)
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
    fun separateDashStreamsUseTheRecordedMetadata() = runTest {
        val work = tempDir()
        try {
            val info = fixture("info.json")
            val runner = FakeRunner { args, dir ->
                when {
                    args.contains("--load-info-json") -> {
                        File(dir, "audio.m4a").writeBytes(byteArrayOf(4, 5, 6))
                        YtDlpResult(0, "", "")
                    }
                    args.contains("--dump-single-json") && args.contains("-f") -> {
                        File(dir, "video.webm").writeBytes(byteArrayOf(7, 8, 9))
                        YtDlpResult(0, info, "")
                    }
                    else -> YtDlpResult(1, "", "unexpected call: ${args.joinToString(" ")}")
                }
            }
            val result = VideoDownloader(runner) { false }
                .fetch("https://www.facebook.com/reel/1", work, mutableListOf())

            assertEquals("video.webm", result.video?.name)
            assertEquals("audio.m4a", result.audio?.name)
            assertEquals(result.audio, result.audioSource)
            assertEquals(43L, result.durationSeconds)
            assertEquals(2, runner.calls.size)
            val audioRun = runner.calls[1]
            assertTrue(audioRun.contains("--load-info-json"))
            assertTrue(audioRun.any { it.endsWith("info.json") })
            assertFalse(audioRun.any { it.startsWith("https://") })
            assertEquals("ba[ext=m4a]/ba", valueOf(audioRun, "-f"))
            assertTrue(File(work, "info.json").isFile)
            assertTrue(File(work, "info.json").readText().contains("\"format_id\""))
            assertTrue(runner.calls.all { !valueOf(it, "-f").contains("+") })
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun aLoginWallMakesTwoCallsAndKeepsTheFirstStderr() = runTest {
        val work = tempDir()
        try {
            val runner = FakeRunner { args, _ ->
                if (args.contains("--skip-download")) {
                    YtDlpResult(1, "", "second: metadata refused")
                } else {
                    YtDlpResult(1, "", "first: login required")
                }
            }
            val warnings = mutableListOf<String>()
            val result = VideoDownloader(runner) { true }
                .fetch("https://www.instagram.com/p/x/", work, warnings)

            assertNull(result.video)
            assertNull(result.audio)
            assertEquals(2, runner.calls.size)
            val downloadIndex = warnings.indexOfFirst { it.startsWith("Video download failed;") }
            val metadataIndex = warnings.indexOfFirst {
                it == "Video metadata lookup failed: second: metadata refused"
            }
            assertTrue("missing metadata warning: $warnings", metadataIndex >= 0)
            assertTrue(
                "the download warning should come before the metadata warning: $warnings",
                downloadIndex in 0 until metadataIndex,
            )
            val download = warnings[downloadIndex]
            assertTrue(download.contains("first: login required"))
            assertFalse(download.contains("second"))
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
            val result = VideoDownloader(runner) { true }
                .fetch("https://www.instagram.com/p/x/", work, warnings)

            assertNull(result.video)
            assertNull(result.audio)
            assertEquals(8L, result.durationSeconds)
            assertEquals(
                listOf("Video download failed; continuing with available text: blocked"),
                warnings,
            )

            // The metadata failure is reported after the download's own failure.
            val empty = FakeRunner { _, _ -> YtDlpResult(1, "", "blocked") }
            val emptyWarnings = mutableListOf<String>()
            VideoDownloader(empty) { true }
                .fetch("https://www.instagram.com/p/x/", work, emptyWarnings)
            assertEquals(
                listOf(
                    "Video download failed; continuing with available text: blocked",
                    "Video metadata lookup failed: blocked",
                ),
                emptyWarnings,
            )
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun aVideoOverTheDownloadBudgetIsRejected() = runTest {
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
            val result = VideoDownloader(runner) { true }
                .fetch("https://www.instagram.com/p/x/", work, warnings)
            assertNull(result.video)
            assertTrue(warnings.any { it.contains("over the 60 MiB safety budget") })
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun anAudioFileOverTheDownloadBudgetIsRejected() = runTest {
        val work = tempDir()
        try {
            val info = fixture("info.json")
            val runner = FakeRunner { args, dir ->
                when {
                    args.contains("--load-info-json") -> {
                        RandomAccessFile(File(dir, "audio.m4a"), "rw").use {
                            it.setLength(61L * 1024 * 1024)
                        }
                        YtDlpResult(0, "", "")
                    }
                    else -> {
                        File(dir, "video.webm").writeBytes(byteArrayOf(7, 8, 9))
                        YtDlpResult(0, info, "")
                    }
                }
            }
            val warnings = mutableListOf<String>()
            val result = VideoDownloader(runner) { false }
                .fetch("https://www.facebook.com/reel/1", work, warnings)
            assertEquals("video.webm", result.video?.name)
            assertNull(result.audio)
            assertTrue(warnings.any { it.contains("Local analysis skipped the downloaded audio") })
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun fetchEnsuresThePinnedDownloaderOnceAndPassesItsWarning() = runTest {
        val work = tempDir()
        try {
            val runner = FakeRunner(pinWarning = YT_DLP_UPDATE_WARNING) { _, dir ->
                File(dir, "video.mp4").writeBytes(byteArrayOf(1, 2, 3))
                YtDlpResult(0, """{"duration":9}""", "")
            }
            val warnings = mutableListOf<String>()
            VideoDownloader(runner) { true }
                .fetch("https://www.instagram.com/p/x/", work, warnings)

            assertEquals(1, runner.pinCalls)
            assertEquals(PinnedYtDlp, runner.release)
            assertEquals(1, runner.calls.size)
            assertTrue(warnings.contains(YT_DLP_UPDATE_WARNING))
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun needsVideoFalseMakesOnlyTheMetadataRun() = runTest {
        val work = tempDir()
        try {
            val runner = FakeRunner { args, _ ->
                if (args.contains("--skip-download")) {
                    YtDlpResult(0, """{"title":"Caption only","duration":15}""", "")
                } else {
                    YtDlpResult(1, "", "the video should not be fetched")
                }
            }
            val warnings = mutableListOf<String>()
            val result = VideoDownloader(runner) { false }
                .fetch("https://www.instagram.com/p/x/", work, warnings, needsVideo = false)

            assertEquals(1, runner.calls.size)
            assertTrue(runner.calls.single().contains("--skip-download"))
            assertFalse(runner.calls.single().contains("-f"))
            assertNull(result.video)
            assertNull(result.audio)
            assertEquals(15L, result.durationSeconds)
            assertTrue(warnings.isEmpty())
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun aTimedOutDownloadBecomesTheFirstFailure() = runTest {
        val work = tempDir()
        try {
            val runner = FakeRunner { args, _ ->
                if (args.contains("--skip-download")) {
                    YtDlpResult(1, "", "metadata failed")
                } else {
                    delay(200_000)
                    YtDlpResult(0, "", "")
                }
            }
            val warnings = mutableListOf<String>()
            VideoDownloader(runner) { true }
                .fetch("https://www.instagram.com/p/x/", work, warnings)

            assertEquals(2, runner.calls.size)
            val combined = warnings.firstOrNull { it.startsWith("Video download failed;") }
                ?: error("the combined download warning should be present")
            assertTrue(combined.contains("timed out after 180 seconds"))
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun aDeadlineThatHasAlreadyPassedSkipsEveryRun() = runTest {
        val work = tempDir()
        try {
            val runner = FakeRunner { _, _ ->
                error("no run should start after the deadline")
            }
            val warnings = mutableListOf<String>()
            VideoDownloader(runner) { true }
                .fetch(
                    "https://www.instagram.com/p/x/",
                    work,
                    warnings,
                    deadlineNanos = System.nanoTime() - 1,
                )

            assertEquals(0, runner.calls.size)
            assertEquals(
                listOf(
                    "The local media analysis deadline was reached during download.",
                    "The local media analysis deadline was reached before the metadata lookup.",
                ),
                warnings,
            )
        } finally {
            work.deleteRecursively()
        }
    }

    private fun valueOf(args: List<String>, option: String): String =
        args[args.indexOf(option) + 1]

    private fun formatOf(args: List<String>): String = valueOf(args, "-f")

    private fun fixture(name: String): String =
        requireNotNull(VideoDownloaderTest::class.java.getResourceAsStream("/media/engine/download/$name")) {
            "missing fixture $name"
        }.bufferedReader().use { it.readText() }

    private fun tempDir(): File = Files.createTempDirectory("video-downloader-test").toFile()

    private class FakeRunner(
        private val pinWarning: String? = null,
        private val handler: suspend (List<String>, File) -> YtDlpResult,
    ) : YtDlpRunner {
        val calls = mutableListOf<List<String>>()
        var pinCalls = 0
        var release: YtDlpRelease? = null

        override suspend fun run(args: List<String>, workDir: File, onLine: (String) -> Unit): YtDlpResult {
            calls += args
            return handler(args, workDir)
        }

        override suspend fun ensurePinned(release: YtDlpRelease): String? {
            pinCalls++
            this.release = release
            return pinWarning
        }
    }
}
