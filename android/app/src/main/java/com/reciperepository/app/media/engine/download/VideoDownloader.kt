package com.reciperepository.app.media.engine.download

import com.reciperepository.app.media.evidence.MAX_DOWNLOAD_BYTES
import com.reciperepository.app.media.evidence.MAX_DOWNLOAD_DIR_BYTES
import java.io.File
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Downloads a social video and its metadata through yt-dlp.
 *
 * yt-dlp is never asked to merge or remux: the server's `bv*+ba` selection
 * needs ffmpeg, which the base app does not ship. A progressive stream is
 * tried first because it is one file for both speech and frames; when a post
 * only offers separate streams, the video stream and the best audio stream
 * are fetched separately. Every failure is a warning with the server's
 * wording, so a caption-only import can still proceed.
 */
class VideoDownloader(private val runner: YtDlpRunner) {

    suspend fun updateYtDlp() {
        runner.update()
    }

    suspend fun fetch(
        url: String,
        workDir: File,
        warnings: MutableList<String> = mutableListOf(),
    ): DownloadedVideo {
        val progressive = runner.run(
            downloadArgs(PROGRESSIVE_FORMAT, "video", withMetadata = true, url, workDir),
            workDir,
        )
        var metadata = parseJsonOutput(progressive.stdout).getOrNull()
        var video = findFile(workDir, "video", VideoExtensions)
        var downloadError = if (progressive.succeeded) null else describeFailure(progressive)

        if (video == null) {
            val separate = runner.run(
                downloadArgs(VIDEO_ONLY_FORMAT, "video", withMetadata = true, url, workDir),
                workDir,
            )
            if (metadata == null) metadata = parseJsonOutput(separate.stdout).getOrNull()
            if (!separate.succeeded) downloadError = describeFailure(separate)
            video = findFile(workDir, "video", VideoExtensions)
        }

        // A progressive file already contains its audio track; a separate
        // video stream does not, so fetch the best audio when needed.
        val audio = if (progressive.succeeded && video != null) {
            null
        } else {
            val result = runner.run(
                downloadArgs(AUDIO_ONLY_FORMAT, "audio", withMetadata = false, url, workDir),
                workDir,
            )
            if (!result.succeeded) downloadError = describeFailure(result)
            findFile(workDir, "audio", AudioExtensions)
        }

        if (metadata == null) metadata = fetchMetadata(url, workDir, warnings)
        if (video == null) warnings += "The downloader returned no usable video file."
        if (video == null && audio == null && metadata == null) {
            warnings += "Video download failed; continuing with available text: " +
                (downloadError ?: "the downloader returned no usable media file")
        }

        val duration = metadata?.let(::metadataDuration)
        if (!withinBudget(workDir, MAX_DOWNLOAD_DIR_BYTES, "the downloaded video", warnings)) {
            return DownloadedVideo(
                video = null,
                audio = null,
                metadataJson = metadata?.toString(),
                durationSeconds = duration,
            )
        }
        val videoWithinLimit = video?.takeIf {
            withinBudget(it, MAX_DOWNLOAD_BYTES, "the downloaded video", warnings)
        }
        return DownloadedVideo(
            video = videoWithinLimit,
            audio = audio,
            metadataJson = metadata?.toString(),
            durationSeconds = duration,
        )
    }

    private fun downloadArgs(
        format: String,
        name: String,
        withMetadata: Boolean,
        url: String,
        workDir: File,
    ): List<String> {
        val args = mutableListOf(
            "--ignore-config",
            "--no-warnings",
            "--no-cache-dir",
            "--no-playlist",
            "--socket-timeout",
            "20",
            "--retries",
            "2",
            "--max-filesize",
            "${MAX_DOWNLOAD_BYTES / (1024 * 1024)}M",
            "-f",
            format,
            "-o",
            File(workDir, "$name.%(ext)s").absolutePath,
        )
        if (withMetadata) {
            args += "--dump-single-json"
            args += "--no-simulate"
        }
        args += url
        return args
    }

    private suspend fun fetchMetadata(url: String, workDir: File, warnings: MutableList<String>): JsonObject? {
        val args = listOf(
            "--ignore-config",
            "--no-warnings",
            "--no-cache-dir",
            "--no-playlist",
            "--skip-download",
            "--dump-single-json",
            "--socket-timeout",
            "20",
            url,
        )
        val result = runner.run(args, workDir)
        if (!result.succeeded) {
            warnings += "Video metadata lookup failed: ${describeFailure(result)}"
            return null
        }
        return parseJsonOutput(result.stdout).getOrElse { error ->
            warnings += "Video metadata was not readable: ${error.message ?: "invalid JSON"}"
            null
        }
    }

    private fun metadataDuration(metadata: JsonObject): Long? {
        val seconds = metadata["duration"]?.jsonPrimitive?.doubleOrNull ?: return null
        if (!seconds.isFinite() || seconds <= 0.0) return null
        return seconds.roundToLong()
    }

    private fun findFile(workDir: File, prefix: String, extensions: Set<String>): File? =
        workDir.listFiles()
            ?.filter {
                it.isFile &&
                    it.length() > 0 &&
                    it.name.startsWith("$prefix.") &&
                    !it.name.endsWith(".part") &&
                    it.extension.lowercase() in extensions
            }
            ?.sortedBy { it.name }
            ?.firstOrNull()

    private fun withinBudget(file: File, limit: Long, what: String, warnings: MutableList<String>): Boolean {
        val bytes = if (file.isDirectory) directorySize(file) else file.length()
        if (bytes <= limit) return true
        warnings += String.format(
            Locale.US,
            "Local analysis skipped %s, which is %.1f MiB, over the %d MiB safety budget.",
            what,
            bytes / (1024.0 * 1024.0),
            limit / (1024 * 1024),
        )
        return false
    }

    private fun directorySize(dir: File): Long =
        dir.listFiles()?.sumOf { if (it.isDirectory) directorySize(it) else it.length() } ?: 0L

    private fun describeFailure(result: YtDlpResult): String =
        result.stderr.trim().ifEmpty { "yt-dlp exited with code ${result.exitCode}" }.take(500)

    private fun parseJsonOutput(stdout: String): Result<JsonObject> {
        runCatching { Json.parseToJsonElement(stdout.trim()).jsonObject }.getOrNull()?.let {
            return Result.success(it)
        }
        val start = stdout.indexOf('{')
        if (start < 0) return Result.failure(IllegalArgumentException("JSON object was not found"))
        val end = stdout.lastIndexOf('}')
        if (end < start) return Result.failure(IllegalArgumentException("JSON object was incomplete"))
        return runCatching { Json.parseToJsonElement(stdout.substring(start, end + 1)).jsonObject }
    }

    private companion object {
        const val PROGRESSIVE_FORMAT = "b[height<=720][ext=mp4]/b[height<=720]/b"
        const val VIDEO_ONLY_FORMAT = "bv*[height<=720][ext=mp4]/bv*[height<=720]/bv*/b"
        const val AUDIO_ONLY_FORMAT = "ba[ext=m4a]/ba/b"
        val VideoExtensions = setOf("mp4", "mkv", "webm", "mov", "m4v")
        val AudioExtensions = setOf("m4a", "mp4", "webm", "ogg", "opus", "mp3", "aac")
    }
}
