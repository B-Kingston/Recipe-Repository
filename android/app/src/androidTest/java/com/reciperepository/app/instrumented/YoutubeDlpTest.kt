package com.reciperepository.app.instrumented

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.reciperepository.app.media.engine.download.PinnedYtDlp
import com.reciperepository.app.media.engine.download.YoutubeDlpRunner
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The bundled Python launcher is extracted from jniLibs and exec()'d on the
 * real device; Robolectric could only pretend. yt-dlp --version needs no
 * network and proves the interpreter, the launcher and the download run.
 */
@RunWith(AndroidJUnit4::class)
class YoutubeDlpTest {

    @Test
    fun bundledYtDlpReportsItsVersion() = runBlocking {
        val workDir = File(appContext.cacheDir, "yt-dlp-version").apply { mkdirs() }
        val result = withTimeout(180_000) {
            YoutubeDlpRunner(appContext).run(listOf("--version"), workDir) { }
        }
        assertEquals(
            "yt-dlp failed: ${result.stderr}\n${result.stdout}",
            0,
            result.exitCode,
        )
        val version = result.stdout.trim()
        assertTrue(
            "unexpected yt-dlp version output: '$version'",
            Regex("""\d{4}\.\d{2}\.\d{2}""").containsMatchIn(version),
        )
    }

    /**
     * Downloads and installs the pinned yt-dlp, then runs it. It needs the
     * network: the first call fetches the pinned zipapp from GitHub. This is
     * also the evidence that the pinned zipapp starts on youtubedl-android's
     * bundled Python; if it fails, the pin and the bundled Python disagree.
     */
    @Test
    fun pinnedReleaseInstallsAndRuns() = runBlocking {
        val runner = YoutubeDlpRunner(appContext)
        val warning = withTimeout(180_000) { runner.ensurePinned(PinnedYtDlp) }
        assertNull("the pinned install failed: $warning", warning)

        val workDir = File(appContext.cacheDir, "yt-dlp-pinned").apply { mkdirs() }
        val result = withTimeout(180_000) {
            runner.run(listOf("--ignore-config", "--no-warnings", "--version"), workDir) { }
        }
        assertEquals("yt-dlp failed: ${result.stderr}\n${result.stdout}", 0, result.exitCode)
        val version = result.stdout.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
        assertEquals(PinnedYtDlp.version, version)
    }
}
