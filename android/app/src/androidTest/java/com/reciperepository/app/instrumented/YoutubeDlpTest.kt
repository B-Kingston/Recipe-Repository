package com.reciperepository.app.instrumented

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.reciperepository.app.media.engine.download.PinnedYtDlp
import com.reciperepository.app.media.engine.download.YoutubeDlpRunner
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
     * network: the first call fetches the pinned zipapp from GitHub, so it
     * only runs with `-e network true` (RR_NETWORK_TESTS=1 in emulator.sh).
     * This is also the evidence that the pinned zipapp starts on
     * youtubedl-android's bundled Python; if it fails, the pin and the bundled
     * Python disagree.
     */
    @Test
    fun pinnedReleaseInstallsAndRuns() = runBlocking {
        assumeTrue(
            "needs network: run with -e network true",
            InstrumentationRegistry.getArguments().getString("network") == "true",
        )
        val runner = YoutubeDlpRunner(appContext)
        val warning = withTimeout(180_000) { runner.ensurePinned(PinnedYtDlp) }
        assertNull("the pinned install failed: $warning", warning)

        assertEquals(PinnedYtDlp.version, version(runner))
    }

    /**
     * Process death between an install's two renames leaves the moved-aside
     * backup behind. Recovery must prefer it over the unfinished target, so a
     * bad pin never becomes the only binary. Beyond the first install it needs
     * no network: the second install fails only on the unreachable URL, so the
     * test is skipped offline.
     */
    @Test
    fun anInterruptedInstallRestoresTheBackup() = runBlocking {
        val installed = withTimeout(180_000) { YoutubeDlpRunner(appContext).ensurePinned(PinnedYtDlp) }
        assumeTrue("the pin is not installed and the network is unavailable: $installed", installed == null)

        val directory = ytDlpDirectory()
        val target = File(directory, "yt-dlp")
        val previous = File(directory, PREVIOUS_NAME)
        val part = File(directory, "yt-dlp-123.part")
        assertTrue("the installed pin could not be moved aside", target.renameTo(previous))
        target.writeText("not a zipapp")
        part.writeText("x")
        preferences().edit().clear().commit()

        val runner = YoutubeDlpRunner(appContext)
        val warning = withTimeout(180_000) {
            runner.ensurePinned(PinnedYtDlp.copy(url = "http://127.0.0.1:9/unreachable"))
        }

        assertNull("recovery did not keep the backup: $warning", warning)
        assertFalse("the backup was left behind", previous.exists())
        assertFalse("the temp file was left behind", part.exists())
        assertEquals(PinnedYtDlp.version, version(runner))
    }

    /**
     * A pin that downloads and hashes correctly but reports another version
     * must roll back to the installed binary. It needs the network: if the
     * pin cannot be installed first, the test is skipped.
     */
    @Test
    fun aPinThatReportsAnotherVersionRollsBack() = runBlocking {
        val runner = YoutubeDlpRunner(appContext)
        val installed = withTimeout(180_000) { runner.ensurePinned(PinnedYtDlp) }
        assumeTrue("the pin is not installed and the network is unavailable: $installed", installed == null)

        val before = version(runner)
        val prefBefore = preferences().getString(KEY_INSTALLED_VERSION, null)

        val warning = withTimeout(180_000) {
            runner.ensurePinned(PinnedYtDlp.copy(version = "0000.00.00"))
        }

        assertEquals(
            "The video downloader could not be updated; the installed version was used.",
            warning,
        )
        assertEquals("the rollback lost the installed binary", before, version(runner))
        assertFalse("the backup was left behind", File(ytDlpDirectory(), PREVIOUS_NAME).exists())
        assertEquals(prefBefore, preferences().getString(KEY_INSTALLED_VERSION, null))
    }

    private suspend fun version(runner: YoutubeDlpRunner): String? {
        val workDir = File(appContext.cacheDir, "yt-dlp-pinned").apply { mkdirs() }
        val result = withTimeout(180_000) {
            runner.run(listOf("--ignore-config", "--no-warnings", "--version"), workDir) { }
        }
        assertEquals("yt-dlp failed: ${result.stderr}\n${result.stdout}", 0, result.exitCode)
        return result.stdout.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    }

    private fun ytDlpDirectory(): File =
        File(appContext.noBackupFilesDir, "youtubedl-android/yt-dlp")

    private fun preferences() =
        appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private companion object {
        const val PREFERENCES = "yt-dlp"
        const val KEY_INSTALLED_VERSION = "installed-version"
        const val PREVIOUS_NAME = "yt-dlp.previous"
    }
}
