package com.reciperepository.app.media.engine.download

import android.media.MediaExtractor
import android.media.MediaFormat
import com.reciperepository.app.media.evidence.MAX_DOWNLOAD_BYTES
import com.reciperepository.app.media.evidence.MAX_DOWNLOAD_DIR_BYTES
import java.io.File
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Downloads a social video and its metadata through yt-dlp.
 *
 * yt-dlp is never asked to merge or remux: the server's `bv*+ba` selection
 * needs ffmpeg, which the base app does not ship. One extraction tries a
 * progressive stream first and then separate streams. When only a video
 * stream arrived, a second run loads its recorded `info.json` to fetch the
 * best audio, so no URL is extracted twice. Every failure is a warning with
 * the server's wording, so a caption-only import can still proceed.
 */
class VideoDownloader(
    private val runner: YtDlpRunner,
    private val audioTrackProbe: (File) -> Boolean = ::hasAudioTrack,
) {

    /**
     * Fetches [url] into [workDir]. [needsVideo] false makes only the cheap
     * metadata call, as the server does for a caption-only import.
     * [deadlineNanos] is a `System.nanoTime()` deadline; every yt-dlp run is
     * capped by the time left and by its own download or metadata limit.
     */
    suspend fun fetch(
        url: String,
        workDir: File,
        warnings: MutableList<String> = mutableListOf(),
        needsVideo: Boolean = true,
        deadlineNanos: Long? = null,
    ): DownloadedVideo {
        runner.ensurePinned(PinnedYtDlp)?.let { warnings += it }

        var metadata: JsonObject? = null
        var video: File? = null
        var audio: File? = null
        var infoFile: File? = null

        if (needsVideo) {
            val download = runWithTimeout(
                downloadArgs(DOWNLOAD_FORMAT, "video", withMetadata = true, url, workDir),
                workDir,
                DOWNLOAD_TIMEOUT_MILLIS,
                deadlineNanos,
            )
            metadata = parseJsonOutput(download.stdout).getOrNull()?.also {
                infoFile = writeInfoJson(workDir, it)
            }
            video = findFile(workDir, "video", VideoExtensions)
            // Report the download run's own outcome before the probe, as the
            // server does; a metadata success must not hide a failed download.
            if (download.exitCode == DEADLINE_EXIT_CODE) {
                warnings += "The local media analysis deadline was reached during download."
            } else if (!download.succeeded) {
                warnings += "Video download failed; continuing with available text: " + describeFailure(download)
            } else if (video == null) {
                warnings += "The downloader returned no usable video file."
            }
            val videoFile = video
            val videoHasAudio = if (videoFile != null && infoFile != null) {
                withContext(Dispatchers.IO) { audioTrackProbe(videoFile) }
            } else {
                true
            }
            val info = infoFile
            if (videoFile != null && info != null && !videoHasAudio) {
                // A failed audio-only run adds no warning: the speech lane
                // already reports unreadable audio.
                runWithTimeout(
                    audioArgs(info, workDir),
                    workDir,
                    DOWNLOAD_TIMEOUT_MILLIS,
                    deadlineNanos,
                )
                audio = findFile(workDir, "audio", AudioExtensions)
            }
        }

        // No JSON means the extraction failed; ask once more for metadata only,
        // never for another format.
        if (metadata == null) {
            val lookup = runWithTimeout(
                metadataArgs(url),
                workDir,
                METADATA_TIMEOUT_MILLIS,
                deadlineNanos,
            )
            if (lookup.exitCode == DEADLINE_EXIT_CODE) {
                warnings += "The local media analysis deadline was reached before the metadata lookup."
            } else if (!lookup.succeeded) {
                warnings += "Video metadata lookup failed: ${describeFailure(lookup)}"
            } else {
                metadata = parseJsonOutput(lookup.stdout).getOrElse { error ->
                    warnings += "Video metadata was not readable: ${error.message ?: "invalid JSON"}"
                    null
                }
            }
        }

        val duration = metadata?.let(::metadataDuration)
        if (!needsVideo) {
            return DownloadedVideo(
                video = null,
                audio = null,
                metadataJson = metadata?.toString(),
                durationSeconds = duration,
            )
        }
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
        val audioWithinLimit = audio?.takeIf {
            withinBudget(it, MAX_DOWNLOAD_BYTES, "the downloaded audio", warnings)
        }
        return DownloadedVideo(
            video = videoWithinLimit,
            audio = audioWithinLimit,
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
        val args = safetyArgs().toMutableList()
        args += listOf(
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

    /** The separate audio run reads the first run's info JSON; no URL is extracted again. */
    private fun audioArgs(infoFile: File, workDir: File): List<String> {
        val args = safetyArgs().toMutableList()
        args += listOf(
            "--load-info-json",
            infoFile.absolutePath,
            "-f",
            AUDIO_ONLY_FORMAT,
            "-o",
            File(workDir, "audio.%(ext)s").absolutePath,
        )
        return args
    }

    private fun metadataArgs(url: String): List<String> = listOf(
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

    private fun safetyArgs(): List<String> = listOf(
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
    )

    private suspend fun runWithTimeout(
        args: List<String>,
        workDir: File,
        capMillis: Long,
        deadlineNanos: Long?,
    ): YtDlpResult {
        val remaining = deadlineNanos
            ?.let { (it - System.nanoTime()) / 1_000_000 }
            ?: Long.MAX_VALUE
        if (remaining <= 0) {
            return YtDlpResult(
                DEADLINE_EXIT_CODE,
                "",
                "the local media analysis deadline was reached",
            )
        }
        val timeout = minOf(capMillis, remaining)
        return withTimeoutOrNull(timeout) {
            runner.run(args, workDir)
        } ?: YtDlpResult(
            TIMEOUT_EXIT_CODE,
            "",
            "yt-dlp timed out after ${(timeout + 999) / 1_000} seconds",
        )
    }

    private fun writeInfoJson(workDir: File, metadata: JsonObject): File =
        File(workDir, INFO_FILE).apply { writeText(metadata.toString()) }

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
        const val DOWNLOAD_FORMAT =
            "b[height<=720][ext=mp4]/b[height<=720]/bv*[height<=720][ext=mp4]/bv*[height<=720]/b/bv*"
        const val AUDIO_ONLY_FORMAT = "ba[ext=m4a]/ba"
        const val INFO_FILE = "info.json"
        const val DOWNLOAD_TIMEOUT_MILLIS = 180_000L
        const val METADATA_TIMEOUT_MILLIS = 45_000L
        const val TIMEOUT_EXIT_CODE = -1
        const val DEADLINE_EXIT_CODE = -2
        val VideoExtensions = setOf("mp4", "mkv", "webm", "mov", "m4v")
        val AudioExtensions = setOf("m4a", "mp4", "webm", "ogg", "opus", "mp3", "aac")
    }
}

/** Whether [file] carries an audio track; MediaExtractor cannot read it, so assume it does. */
private fun hasAudioTrack(file: File): Boolean = runCatching {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        (0 until extractor.trackCount).any { index ->
            extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                ?.startsWith("audio/") == true
        }
    } finally {
        extractor.release()
    }
}.getOrDefault(true)
