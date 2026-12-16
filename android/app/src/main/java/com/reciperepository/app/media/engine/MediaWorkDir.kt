package com.reciperepository.app.media.engine

import com.reciperepository.app.media.evidence.STALE_WORKDIR_AGE_MILLIS
import java.io.Closeable
import java.io.File
import java.io.IOException

/**
 * One import's private scratch directory under `cacheDir/media/<runId>`.
 *
 * Open it with [use][kotlin.io.use] so every outcome — including cancellation
 * and failure — removes the downloaded video and decoded audio. Directories
 * left by a crashed run are swept once they are older than
 * [STALE_WORKDIR_AGE_MILLIS], as the server's `cleanup_stale_workdirs` does
 * before every extraction.
 */
class MediaWorkDir private constructor(val dir: File) : Closeable {

    override fun close() {
        dir.deleteRecursively()
    }

    companion object {
        private const val MEDIA_DIR = "media"

        /** Creates a fresh work directory, first evicting stale ones. */
        fun open(cacheDir: File, runId: String): MediaWorkDir {
            require(runId.matches(RunIdPattern)) { "invalid media run id: $runId" }
            sweepStale(cacheDir)
            val mediaRoot = File(cacheDir, MEDIA_DIR)
            val dir = File(mediaRoot, runId)
            // A retried run reuses its id; start from an empty directory so stale
            // downloads or audio cannot satisfy the new attempt.
            if (dir.exists()) dir.deleteRecursively()
            if (!dir.mkdirs() && !dir.isDirectory) {
                throw IOException("Could not create the media work directory: $dir")
            }
            return MediaWorkDir(dir)
        }

        /** Removes work directories a crashed run left more than six hours ago. */
        fun sweepStale(cacheDir: File, nowMillis: Long = System.currentTimeMillis()) {
            val mediaRoot = File(cacheDir, MEDIA_DIR)
            mediaRoot.listFiles()
                ?.filter { it.isDirectory && nowMillis - it.lastModified() > STALE_WORKDIR_AGE_MILLIS }
                ?.forEach { it.deleteRecursively() }
        }

        private val RunIdPattern = Regex("[A-Za-z0-9._-]+")
    }
}
