package com.reciperepository.app.media.importer

import com.reciperepository.app.media.engine.frames.AnalyzedFrame
import com.reciperepository.app.media.engine.frames.ThumbCandidate
import com.reciperepository.app.media.evidence.OcrSnippet
import com.reciperepository.app.media.evidence.TranscriptSegment
import java.io.File

/**
 * The post's caption plus the downloaded media the other lanes read. On the
 * server the caption and the download are one stage of
 * src/media.rs::extract_in_directory; on Android yt-dlp fetches both in one
 * pass, so they share an adapter.
 */
data class ImportedPost(
    val title: String,
    val description: String,
    val durationSeconds: Long?,
    /** The file whose frames the on-screen lane reads, when the download produced one. */
    val video: File?,
    /** The file whose audio track speech reads; the video itself when no separate stream came. */
    val audioSource: File?,
)

/** Stage one: the page caption and the downloaded video and audio. */
interface CaptionSource {
    /**
     * [withCaption] mirrors an unticked caption box: the page fetch is skipped
     * entirely. [needsVideo] is false when speech and on-screen text are both
     * unticked, so a caption-only import never downloads the video bytes.
     */
    suspend fun fetch(
        url: String,
        withCaption: Boolean,
        needsVideo: Boolean,
        workDir: File,
        warnings: MutableList<String>,
    ): ImportedPost
}

/** The audio lane's speech recognition; absent when no model is installed. */
interface SpeechLane {
    /** A missing model skips the channel with a note instead of failing the import. */
    fun isAvailable(): Boolean

    suspend fun transcribe(source: File, warnings: MutableList<String>): List<TranscriptSegment>
}

/** One on-screen lane pass: the collapsed cards plus the per-frame readings the details show. */
data class OnScreenTextReading(
    val snippets: List<OcrSnippet> = emptyList(),
    val captures: List<ImportCapture> = emptyList(),
    /** Photo-heuristic samples collected from the OCR frames, so the photo lane need not decode again. */
    val photoFrames: List<AnalyzedFrame> = emptyList(),
)

/** The OCR lane: frame signals, the frame plan, recognition and the temporal collapse. */
interface OnScreenTextLane {
    suspend fun read(
        video: File,
        durationSeconds: Long?,
        warnings: MutableList<String>,
    ): OnScreenTextReading
}

/** Dish-photo candidates, best first; a missing set never fails the import. */
interface PhotoLane {
    suspend fun candidates(
        video: File,
        ocrSeconds: List<Long>,
        durationSeconds: Long?,
        warnings: MutableList<String>,
        analyzedFrames: List<AnalyzedFrame> = emptyList(),
    ): List<ThumbCandidate>
}

/** The four replaceable engines one import runs. */
data class ImportLanes(
    val caption: CaptionSource,
    val speech: SpeechLane,
    val onScreenText: OnScreenTextLane,
    val photos: PhotoLane,
)
