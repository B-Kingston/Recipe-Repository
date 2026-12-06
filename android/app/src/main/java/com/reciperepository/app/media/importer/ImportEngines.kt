package com.reciperepository.app.media.importer

import android.media.MediaMetadataRetriever
import com.reciperepository.app.domain.trimUnicode
import com.reciperepository.app.media.engine.audio.AudioDecoder
import com.reciperepository.app.media.engine.download.VideoDownloader
import com.reciperepository.app.media.engine.frames.DishPhotoCandidates
import com.reciperepository.app.media.engine.frames.FrameSampler
import com.reciperepository.app.media.engine.frames.ThumbCandidate
import com.reciperepository.app.media.engine.ocr.TextRecognizer
import com.reciperepository.app.media.engine.page.PageMetadata
import com.reciperepository.app.media.engine.page.PageMetadataFetcher
import com.reciperepository.app.media.engine.page.accountTitle
import com.reciperepository.app.media.engine.page.boundedText
import com.reciperepository.app.media.engine.stt.SherpaSpeechToText
import com.reciperepository.app.media.engine.stt.SttModel
import com.reciperepository.app.media.engine.stt.SttModelManager
import com.reciperepository.app.media.evidence.FrameSample
import com.reciperepository.app.media.evidence.OCR_FRAME_WIDTH
import com.reciperepository.app.media.evidence.OCR_SCAN_HZ
import com.reciperepository.app.media.evidence.TranscriptSegment
import com.reciperepository.app.media.evidence.collapseOcrReadings
import com.reciperepository.app.media.evidence.frameCapture
import com.reciperepository.app.media.evidence.planOcrJobs
import java.io.File
import kotlin.math.roundToLong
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
        workDir: File,
        warnings: MutableList<String>,
    ): ImportedPost {
        val page = if (withCaption) pages.fetch(url) else PageMetadata.EMPTY
        val downloaded = downloader.fetch(url, workDir, warnings)
        val metadata = downloaded.metadataJson?.let(::jsonObject)
        var title = page.title
        var description = page.description
        if (withCaption && metadata != null) {
            if (title.trimUnicode().isEmpty()) metadata.caption("title")?.let { title = boundedText(it) }
            metadata.caption("description")?.let { description = boundedText(it) }
        }
        return ImportedPost(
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
 * The production on-screen lane: sample the change timeline, plan frames,
 * decode only the planned ones, read them with ML Kit, and collapse the
 * readings into cards with the evidence module's ported gates.
 */
class MlKitOnScreenTextLane : OnScreenTextLane {

    override suspend fun read(video: File, warnings: MutableList<String>): OnScreenTextReading =
        FrameSampler(video).use { sampler ->
            val signals = sampler.sample(warnings)
            if (signals.isEmpty()) return@use OnScreenTextReading()
            // The server's FrameSample names extracted JPEGs; here the sample
            // timeline is the frame list and every frame is decoded on demand.
            val plan = planOcrJobs(
                FrameSample(
                    frames = signals.indices.map { "frame-$it" },
                    interval = 1,
                    signals = signals,
                ),
                OCR_SCAN_HZ,
            )
            warnings += plan.warnings
            if (plan.jobs.isEmpty()) return@use OnScreenTextReading()
            TextRecognizer().use { recognizer ->
                val captures = plan.jobs.map { job ->
                    val bitmap = sampler.frameAt(job.seconds, OCR_FRAME_WIDTH) ?: return@map null
                    try {
                        frameCapture(recognizer.recognize(bitmap, warnings))
                    } finally {
                        bitmap.recycle()
                    }
                }
                val outcome = collapseOcrReadings(plan.jobs, captures.map { it?.cleaned })
                OnScreenTextReading(
                    snippets = outcome.snippets,
                    captures = plan.jobs.mapIndexed { slot, job ->
                        ImportCapture(
                            seconds = job.seconds.roundToLong().coerceAtLeast(0),
                            raw = captures[slot]?.raw.orEmpty(),
                            cleaned = captures[slot]?.cleaned?.display(),
                        )
                    },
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
    ): List<ThumbCandidate> = extractor.extract(video, ocrSeconds, durationSeconds, warnings)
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
