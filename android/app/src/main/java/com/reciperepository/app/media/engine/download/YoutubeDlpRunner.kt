package com.reciperepository.app.media.engine.download

import android.content.Context
import com.reciperepository.app.media.engine.await
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The bundled yt-dlp behind [YtDlpRunner]. It is deliberately the only file
 * that mentions youtubedl-android, so a later import pack can replace it with
 * its own launcher without touching [VideoDownloader]. No ffmpeg is used: the
 * downloader asks for streams played back as downloaded.
 */
class YoutubeDlpRunner(
    context: Context,
    private val client: OkHttpClient = OkHttpClient(),
) : YtDlpRunner {

    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    @Volatile private var initialized = false

    override suspend fun run(
        args: List<String>,
        workDir: File,
        onLine: (String) -> Unit,
    ): YtDlpResult {
        if (!workDir.isDirectory) {
            return YtDlpResult(-1, "", "the work directory does not exist")
        }
        val initError = withContext(Dispatchers.IO) {
            try {
                ensureInitialized()
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                error
            }
        }
        if (initError != null) {
            return YtDlpResult(-1, "", initError.message ?: initError.javaClass.simpleName)
        }
        return suspendCancellableCoroutine { continuation ->
            val processId = UUID.randomUUID().toString()
            thread(name = "yt-dlp-$processId", isDaemon = true) {
                try {
                    val request = YoutubeDLRequest(emptyList()).addCommands(args)
                    val response = YoutubeDL.getInstance().execute(request, processId) { _, _, line ->
                        onLine(line)
                    }
                    if (continuation.isActive) {
                        continuation.resume(YtDlpResult(response.exitCode, response.out, response.err))
                    }
                } catch (_: YoutubeDL.CanceledException) {
                    // The caller cancelled; its continuation is already done.
                } catch (error: Exception) {
                    if (continuation.isActive) {
                        continuation.resume(
                            YtDlpResult(
                                exitCode = EXIT_FAILURE,
                                stdout = "",
                                stderr = error.message ?: error.javaClass.simpleName,
                            ),
                        )
                    }
                }
            }
            continuation.invokeOnCancellation {
                YoutubeDL.getInstance().destroyProcessById(processId)
            }
        }
    }

    override suspend fun ensurePinned(release: YtDlpRelease): String? = withContext(Dispatchers.IO) {
        val installed = withTimeoutOrNull(INSTALL_TIMEOUT_MS) {
            try {
                ensureInitialized()
                val target = ytDlpFile()
                recoverInterruptedInstall(target, release)
                val recorded = preferences.getString(KEY_INSTALLED_VERSION, null)
                if (recorded == release.version && target.isFile) {
                    return@withTimeoutOrNull true
                }
                if (recorded == null && readVersion() == release.version) {
                    preferences.edit().putString(KEY_INSTALLED_VERSION, release.version).apply()
                    return@withTimeoutOrNull true
                }
                install(release, target)
                true
            } catch (cancelled: CancellationException) {
                // A real cancellation must reach withTimeoutOrNull; an install
                // failure is just the warning.
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
        if (installed == true) null else YT_DLP_UPDATE_WARNING
    }

    /**
     * youtubedl-android's `init` only copies its bundled binary when the file
     * is missing, so replacing it here survives process starts.
     */
    private fun ytDlpFile(): File {
        val base = File(appContext.noBackupFilesDir, YoutubeDL.baseName)
        return File(File(base, YoutubeDL.ytdlpDirName), YoutubeDL.ytdlpBin)
    }

    /**
     * Process death in the middle of [install] leaves both the moved-aside
     * backup and a half-downloaded temp file behind. The backup is then the
     * last binary known to run, so it must be restored before the next install
     * can move the current one aside; otherwise a bad pin becomes the only
     * copy there is.
     */
    private fun recoverInterruptedInstall(target: File, release: YtDlpRelease) {
        val directory = target.parentFile ?: return
        directory.listFiles()
            ?.filter { it.name.startsWith("yt-dlp-") && it.name.endsWith(".part") }
            ?.forEach { it.delete() }
        val previous = File(directory, PREVIOUS_NAME)
        if (!previous.exists()) return
        if (preferences.getString(KEY_INSTALLED_VERSION, null) == release.version && target.isFile) {
            // The install finished; only the backup's deletion was lost.
            previous.delete()
        } else {
            target.delete()
            previous.renameTo(target)
        }
    }

    private suspend fun readVersion(): String? {
        val result = run(listOf("--ignore-config", "--no-warnings", "--version"), appContext.cacheDir)
        if (!result.succeeded) return null
        return result.stdout.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    }

    private suspend fun install(release: YtDlpRelease, target: File) {
        val directory = target.parentFile ?: throw IOException("the yt-dlp directory is unavailable")
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IOException("the yt-dlp directory could not be created")
        }
        val temporary = File.createTempFile("yt-dlp-", ".part", directory)
        val previous = File(directory, PREVIOUS_NAME)
        var needsRestore = false
        try {
            download(release, temporary)
            if (!temporary.setExecutable(true, false)) {
                throw IOException("the downloaded yt-dlp is not executable")
            }
            previous.delete()
            if (target.exists()) {
                if (!target.renameTo(previous)) {
                    throw IOException("the installed yt-dlp could not be moved aside")
                }
                needsRestore = true
            }
            if (!temporary.renameTo(target)) {
                throw IOException("the downloaded yt-dlp could not be installed")
            }
            needsRestore = true
            // The pin is only recorded once the zipapp starts on the bundled
            // Python, so a bad pin is retried next import instead of breaking
            // every download from now on.
            val installed = readVersion()
            if (installed != release.version) {
                throw IOException("the pinned yt-dlp did not start")
            }
            previous.delete()
            needsRestore = false
            preferences.edit().putString(KEY_INSTALLED_VERSION, release.version).apply()
        } finally {
            withContext(NonCancellable) {
                temporary.delete()
                if (needsRestore) {
                    target.delete()
                    if (previous.exists()) previous.renameTo(target)
                }
            }
        }
    }

    private suspend fun download(release: YtDlpRelease, target: File) {
        val request = Request.Builder()
            .url(release.url)
            // The zipapp's digest is over the bytes as uploaded; gzip would change them.
            .header("Accept-Encoding", "identity")
            .build()
        val response = client.newCall(request).await()
        response.use {
            if (!it.isSuccessful) throw IOException("the yt-dlp download failed (HTTP ${it.code})")
            val digest = MessageDigest.getInstance("SHA-256")
            FileOutputStream(target).use { output ->
                it.body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_RELEASE_BYTES) throw IOException("the yt-dlp download is too large")
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (digest.digest().toHex() != release.sha256) {
                throw IOException("the yt-dlp download did not match its pinned digest")
            }
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") {
        (it.toInt() and 0xFF).toString(16).padStart(2, '0')
    }

    private fun ensureInitialized() {
        if (initialized) return
        synchronized(this) {
            if (!initialized) {
                YoutubeDL.getInstance().init(appContext)
                initialized = true
            }
        }
    }

    private companion object {
        const val PREFERENCES = "yt-dlp"
        const val KEY_INSTALLED_VERSION = "installed-version"
        const val PREVIOUS_NAME = "yt-dlp.previous"
        const val INSTALL_TIMEOUT_MS = 90_000L
        const val EXIT_FAILURE = -1
        const val MAX_RELEASE_BYTES = 32L * 1024 * 1024
    }
}
