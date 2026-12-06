package com.reciperepository.app.media.engine.download

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * The bundled yt-dlp behind [YtDlpRunner]. It is deliberately the only file
 * that mentions youtubedl-android, so a later import pack can replace it with
 * its own launcher without touching [VideoDownloader]. No ffmpeg is used: the
 * downloader asks for streams played back as downloaded.
 */
class YoutubeDlpRunner(context: Context) : YtDlpRunner {

    private val appContext = context.applicationContext
    @Volatile private var initialized = false

    override suspend fun run(
        args: List<String>,
        workDir: File,
        onLine: (String) -> Unit,
    ): YtDlpResult = suspendCancellableCoroutine { continuation ->
        if (!workDir.isDirectory) {
            continuation.resume(YtDlpResult(-1, "", "the work directory does not exist"))
            return@suspendCancellableCoroutine
        }
        try {
            ensureInitialized()
        } catch (error: Exception) {
            continuation.resumeWithException(error)
            return@suspendCancellableCoroutine
        }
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

    override suspend fun update() = withContext(Dispatchers.IO) {
        ensureInitialized()
        YoutubeDL.getInstance().updateYoutubeDL(appContext)
        Unit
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
        const val EXIT_FAILURE = -1
    }
}
