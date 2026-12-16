package com.reciperepository.app.ui.add

import com.reciperepository.app.media.engine.frames.AnalyzedFrame
import com.reciperepository.app.media.engine.frames.ThumbCandidate
import com.reciperepository.app.media.evidence.TranscriptSegment
import com.reciperepository.app.media.importer.CaptionSource
import com.reciperepository.app.media.importer.ImportLanes
import com.reciperepository.app.media.importer.ImportedPost
import com.reciperepository.app.media.importer.OnScreenTextLane
import com.reciperepository.app.media.importer.OnScreenTextReading
import com.reciperepository.app.media.importer.PhotoLane
import com.reciperepository.app.media.importer.SpeechLane
import java.io.File

/**
 * The engines an importer needs but that no screen test reaches: Add only starts
 * runs, and the import page test drives the stored row by hand.
 */
internal fun unusedImportLanes(): ImportLanes = ImportLanes(
    caption = object : CaptionSource {
        override suspend fun fetch(
            url: String,
            withCaption: Boolean,
            needsVideo: Boolean,
            workDir: File,
            warnings: MutableList<String>,
        ): ImportedPost = error("unused")
    },
    speech = object : SpeechLane {
        override fun isAvailable(): Boolean = false

        override suspend fun transcribe(source: File, warnings: MutableList<String>): List<TranscriptSegment> =
            error("unused")
    },
    onScreenText = object : OnScreenTextLane {
        override suspend fun read(
            video: File,
            durationSeconds: Long?,
            warnings: MutableList<String>,
        ): OnScreenTextReading = error("unused")
    },
    photos = object : PhotoLane {
        override suspend fun candidates(
            video: File,
            ocrSeconds: List<Long>,
            durationSeconds: Long?,
            warnings: MutableList<String>,
            analyzedFrames: List<AnalyzedFrame>,
        ): List<ThumbCandidate> = error("unused")
    },
)
