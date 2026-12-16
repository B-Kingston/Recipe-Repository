package com.reciperepository.app.media.importer

import android.media.MediaMetadataRetriever
import com.reciperepository.app.domain.trimUnicode
import com.reciperepository.app.media.engine.audio.AudioDecoder
import com.reciperepository.app.media.engine.download.VideoDownloader
import com.reciperepository.app.media.engine.frames.AnalyzedFrame
import com.reciperepository.app.media.engine.frames.DishPhotoCandidates
import com.reciperepository.app.media.engine.frames.FrameSampler
import com.reciperepository.app.media.engine.frames.ThumbCandidate
import com.reciperepository.app.media.engine.frames.analyzePhotoFrame
import com.reciperepository.app.media.engine.ocr.TextRecognizer
import com.reciperepository.app.media.engine.page.PageMetadata
import com.reciperepository.app.media.engine.page.PageMetadataFetcher
import com.reciperepository.app.media.engine.page.accountTitle
import com.reciperepository.app.media.engine.page.boundedText
import com.reciperepository.app.media.engine.stt.SherpaSpeechToText
import com.reciperepository.app.media.engine.stt.SttModel
import com.reciperepository.app.media.engine.stt.SttModelManager
import com.reciperepository.app.media.evidence.OCR_FRAME_WIDTH
import com.reciperepository.app.media.evidence.TranscriptSegment
import com.reciperepository.app.media.evidence.collapseOcrReadings
import com.reciperepository.app.media.evidence.frameCapture
import com.reciperepository.app.media.evidence.planOcrJobs
import java.io.File
import kotlin.math.roundToLong
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The production caption lane: the Open Graph page fetch, then yt-dlp's
 * download with its metadata (src/media.rs::extract_in_directory). yt-dlp's
 * caption wins over the page's, as the server prefers the extractor's view of
 * a post.
 */
class YtDlpCaptionSource(
    private val downloader: VideoDownloader,
    private val pages: PageMetadataFetcher,
) : CaptionSource {

    override suspend fun fetch(
        url: String,
        withCaption: Boolean,
        needsVideo: Boolean,
        workDir: File,
        warnings: MutableList<String>,
    ): ImportedPost = coroutineScope {
        // The page and yt-dlp both parse the same post; overlapping them hides
        // the page fetch behind the download.
        val page = if (withCaption) async { pages.fetch(url) } else null
        val downloaded = downloader.fetch(url, workDir, warnings, needsVideo)
        val pageMetadata = page?.await() ?: PageMetadata.EMPTY
        val metadata = downloaded.metadataJson?.let(::jsonObject)
        var title = pageMetadata.title
        var description = pageMetadata.description
        if (withCaption && metadata != null) {
            if (title.trimUnicode().isEmpty()) metadata.caption("title")?.let { title = boundedText(it) }
            metadata.caption("description")?.let { description = boundedText(it) }
        }
        ImportedPost(
            title = accountTitle(title, description),
            description = description,
            // Instagram hands yt-dlp no duration; the container has one.
            durationSeconds = downloaded.durationSeconds ?: probedDuration(downloaded.video),
            video = downloaded.video,
            audioSource = downloaded.audioSource,
        )
    }
}

/** The production speech lane: decode 16 kHz mono, then sherpa-onnx. */
class SherpaSpeechLane(
    private val decoder: AudioDecoder,
    private val models: SttModelManager,
) : SpeechLane {

    override fun isAvailable(): Boolean = installedModel() != null

    override suspend fun transcribe(source: File, warnings: MutableList<String>): List<TranscriptSegment> {
        val model = installedModel() ?: return emptyList()
        val samples = decoder.decode(source, warnings)
        if (samples.isEmpty()) return emptyList()
        return SherpaSpeechToText(model, models.modelDir(model), models.vadFile).use {
            it.transcribe(samples, warnings)
        }
    }

    /** The default recogniser when it is installed, else whichever one is. */
    private fun installedModel(): SttModel? =
        SttModel.Default.takeIf(models::isInstalled) ?: models.models.firstOrNull(models::isInstalled)
}

/**
 * The production on-screen lane: plan the 1 Hz frame grid, decode each frame
 * once with ML Kit, collapse the readings into cards, and collect dish-photo
 * analysis from those same bitmaps so the photo lane need not decode again.
 */
class MlKitOnScreenTextLane : OnScreenTextLane {

    override suspend fun read(
        video: File,
        durationSeconds: Long?,
        warnings: MutableList<String>,
    ): OnScreenTextReading =
        FrameSampler(video).use { sampler ->
            val duration = sampler.durationSeconds ?: durationSeconds?.toDouble()
            val plan = planOcrJobs(duration)
            if (plan.isEmpty()) return@use OnScreenTextReading()
            TextRecognizer().use { recognizer ->
                val photoFrames = mutableListOf<AnalyzedFrame>()
                val captures = plan.map { job ->
                    val bitmap = sampler.frameAt(job.seconds, OCR_FRAME_WIDTH) ?: return@map null
                    analyzePhotoFrame(bitmap, job.seconds)?.let { photoFrames += it }
                    try {
                        frameCapture(recognizer.recognize(bitmap, warnings))
                    } finally {
                        bitmap.recycle()
                    }
                }
                val outcome = collapseOcrReadings(plan, captures.map { it?.cleaned })
                OnScreenTextReading(
                    snippets = outcome.snippets,
                    captures = plan.mapIndexed { slot, job ->
                        ImportCapture(
                            seconds = job.seconds.roundToLong().coerceAtLeast(0),
                            raw = captures[slot]?.raw.orEmpty(),
                            cleaned = captures[slot]?.cleaned?.display(),
                        )
                    },
                    photoFrames = photoFrames,
                )
            }
        }
}

/** The production dish-photo lane: the server's heuristic order, without embeddings. */
class FramePhotoLane : PhotoLane {

    private val extractor = DishPhotoCandidates()

    override suspend fun candidates(
        video: File,
        ocrSeconds: List<Long>,
        durationSeconds: Long?,
        warnings: MutableList<String>,
        analyzedFrames: List<AnalyzedFrame>,
    ): List<ThumbCandidate> =
        extractor.extract(video, ocrSeconds, durationSeconds, warnings, analyzedFrames)
}

private fun jsonObject(json: String): JsonObject? =
    runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull()

/** One non-blank string field, as src/media.rs::string_field reads it. */
private fun JsonObject.caption(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.trimUnicode().isNotEmpty() }

private fun probedDuration(video: File?): Long? {
    if (video == null) return null
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(video.absolutePath)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toDoubleOrNull()
            ?.div(1_000.0)
            ?.roundToLong()
            ?.takeIf { it > 0 }
    } catch (_: Exception) {
        null
    } finally {
        retriever.release()
    }
}
