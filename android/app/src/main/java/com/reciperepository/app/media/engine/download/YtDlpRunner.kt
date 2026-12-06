package com.reciperepository.app.media.engine.download

import java.io.File

/** What a yt-dlp invocation printed: one line-oriented process result. */
data class YtDlpResult(val exitCode: Int, val stdout: String, val stderr: String) {
    val succeeded: Boolean get() = exitCode == 0
}

/**
 * Runs yt-dlp without the engines knowing whether it is the bundled
 * youtubedl-android Python or the app's later self-contained launcher.
 */
interface YtDlpRunner {
    suspend fun run(
        args: List<String>,
        workDir: File,
        onLine: (String) -> Unit = {},
    ): YtDlpResult

    /** Updates the yt-dlp binary in place; a later launcher may no-op. */
    suspend fun update()
}
