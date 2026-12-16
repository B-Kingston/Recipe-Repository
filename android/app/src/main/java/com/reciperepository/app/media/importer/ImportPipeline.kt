package com.reciperepository.app.media.importer

import com.reciperepository.app.ai.flow.MediaCleaner
import com.reciperepository.app.ai.flow.RecipeGenerator
import com.reciperepository.app.data.repo.DraftRepository
import com.reciperepository.app.data.repo.ThumbCandidate as StoredThumbCandidate
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.GENERIC_FAILURE
import com.reciperepository.app.domain.splitWhitespace
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.domain.trimUnicode
import com.reciperepository.app.media.engine.MediaWorkDir
import com.reciperepository.app.media.engine.frames.ThumbCandidate
import com.reciperepository.app.media.evidence.MAX_MEDIA_JOB_SECONDS
import com.reciperepository.app.media.evidence.MAX_MEDIA_SECONDS
import com.reciperepository.app.media.evidence.MediaEvidence
import com.reciperepository.app.media.evidence.TranscriptSegment
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout

/**
 * Runs one stored import: local analysis (caption, speech and on-screen lanes
 * in parallel, then dish photos) under the media deadline and one process-wide
 * permit, then the cleaner, the recipe draft, and the photos on it. Port of
 * src/ai.rs::run_media_import and src/media.rs's lane rules: a lane that fails
 * contributes a warning, never a failed import.
 */
internal class ImportPipeline(
    private val store: ImportRunStore,
    private val cacheDir: File,
    private val lanes: ImportLanes,
    private val cleaner: () -> MediaCleaner,
    private val generator: () -> RecipeGenerator,
    private val drafts: DraftRepository,
    private val analysisTimeoutMillis: Long = LOCAL_ANALYSIS_TIMEOUT_MILLIS,
) {

    /** The run currently holding the local-analysis permit; null while it is free. */
    val activeAnalysis = MutableStateFlow<String?>(null)

    suspend fun run(runId: String) {
        val stored = store.find(runId) ?: return
        if (stored.status != ImportStatus.Running) return
        try {
            execute(stored)
        } catch (e: TimeoutCancellationException) {
            // Extraction's own deadline is handled in execute; this one is an AI call's limit.
            fail(runId, GENERIC_FAILURE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError) {
            fail(runId, e.userMessage, e.needsSettings)
        } catch (_: Exception) {
            fail(runId, GENERIC_FAILURE)
        }
    }

    private suspend fun execute(stored: ImportRun) {
        val state = RunState(store, stored)
        val extracted = try {
            extractWithinPermit(state)
        } catch (e: TimeoutCancellationException) {
            fail(stored.id, LOCAL_ANALYSIS_DEADLINE)
            return
        }

        state.update { it.copy(stage = ImportStage.Clean) }
        val cleaned = cleaner().clean(extracted.evidence)
        state.update { it.copy(details = it.details.copy(cleanedRecipeText = cleaned.cleanedRecipeText)) }

        state.update { it.copy(stage = ImportStage.Generate) }
        val draftId = generator().generate(prompt = "", evidence = cleaned, notes = state.current.notes)
        // The run must not point at the draft before its dish photos are there:
        // the draft screen loads once and would never show them.
        storePhotos(draftId, extracted.photos, state)
        state.update { it.copy(draftId = draftId, status = ImportStatus.Done) }
    }

    /**
     * One local analysis at a time, as src/media.rs's MEDIA_JOB_LIMIT=1 slot
     * does: decoding, speech and OCR are memory-heavy on a phone. A waiting
     * run keeps the server's waiting picture (extract stage, channels
     * waiting), and reports which run holds the slot so its notification can
     * say it is queued. The work directory is removed before the permit is
     * released, so a queued run never inherits another's scratch space.
     */
    private suspend fun extractWithinPermit(state: RunState): Extracted =
        MEDIA_PERMIT.withPermit {
            activeAnalysis.value = state.current.id
            try {
                withTimeout(analysisTimeoutMillis) {
                    MediaWorkDir.open(cacheDir, state.current.id).use { workDir -> extract(state, workDir.dir) }
                }
            } finally {
                activeAnalysis.value = null
            }
        }

    /** Extraction and dish photos stay inside the work directory and the media deadline. */
    private suspend fun extract(state: RunState, workDir: File): Extracted {
        val options = state.current.options
        val warnings = mutableListOf<String>()
        val post = lanes.caption.fetch(
            state.current.sourceUrl,
            options.caption,
            options.speech || options.onScreenText,
            workDir,
            warnings,
        )
        val caption = captionChannel(options, post.title, post.description)
        state.update {
            it.copy(caption = caption, details = details(post, transcript = "", OnScreenTextReading()))
        }
        if (post.durationSeconds != null && post.durationSeconds > MAX_MEDIA_SECONDS) {
            warnings += "The video is ${post.durationSeconds} seconds long; local analysis is limited " +
                "to the first $MAX_MEDIA_SECONDS seconds."
        }

        val speechAvailable = options.speech && lanes.speech.isAvailable()
        val analysis = runLanes(lanes, post, options, speechAvailable)
        warnings += analysis.warnings
        val reading = analysis.onScreen.value
        val transcript = transcriptText(analysis.speech.value)
        val video = post.video
        val channels = ImportChannels(
            caption = caption,
            speech = speechChannel(
                options,
                speechAvailable,
                video != null,
                transcript,
                analysis.speech.crashed,
            ),
            onScreenText = ocrChannel(options, video != null, reading, analysis.onScreen.crashed),
        )
        if (post.description.trimUnicode().isEmpty() &&
            transcript.trimUnicode().isEmpty() &&
            reading.snippets.isEmpty()
        ) {
            state.update {
                it.withChannels(channels).copy(
                    details = details(post, transcript, reading),
                    warnings = warnings.toList(),
                )
            }
            throw AppError.BadRequest(if (warnings.isEmpty()) NO_EVIDENCE else NO_EVIDENCE + TOOL_HINT)
        }
        if (options.speech && speechAvailable && transcript.trimUnicode().isEmpty()) warnings += NO_AUDIO
        if (options.onScreenText && reading.snippets.isEmpty()) warnings += NO_OCR

        val evidence = MediaEvidence.assemble(
            sourceUrl = state.current.sourceUrl,
            title = post.title,
            description = post.description,
            durationSeconds = post.durationSeconds,
            transcriptSegments = analysis.speech.value,
            ocr = reading.snippets,
            warnings = warnings.toList(),
        )
        state.update {
            it.withChannels(channels).copy(
                details = details(post, evidence.audioTranscript, reading),
                warnings = warnings.toList(),
            )
        }

        val photos = if (video != null) {
            lane("dish photo", warnings, emptyList()) {
                lanes.photos.candidates(
                    video,
                    evidence.ocr.map { it.timestampSeconds },
                    evidence.durationSeconds,
                    warnings,
                    reading.photoFrames,
                )
            }.value
        } else {
            emptyList()
        }
        if (warnings.size != state.current.warnings.size) {
            state.update { it.copy(warnings = warnings.toList()) }
        }
        return Extracted(evidence, photos)
    }

    private suspend fun storePhotos(draftId: String, photos: List<ThumbCandidate>, state: RunState) {
        if (photos.isEmpty()) return
        try {
            drafts.storeThumbnails(
                draftId,
                photos.map { StoredThumbCandidate(it.seconds, it.jpeg) },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            state.update { it.copy(warnings = it.warnings + DISH_PHOTO_FAILURE) }
        }
    }

    private suspend fun fail(runId: String, message: String, needsSettings: Boolean = false) {
        val run = store.find(runId) ?: return
        if (run.status != ImportStatus.Running) return
        store.update(
            run.settleUnread().copy(
                status = ImportStatus.Failed,
                errorMessage = message,
                needsSettings = needsSettings,
                updatedAt = stamp(),
            ),
        )
    }

    private class Extracted(val evidence: MediaEvidence, val photos: List<ThumbCandidate>)

    private class RunState(private val store: ImportRunStore, initial: ImportRun) {
        var current: ImportRun = initial
            private set

        suspend fun update(change: (ImportRun) -> ImportRun) {
            current = change(current).copy(updatedAt = stamp())
            store.update(current)
        }
    }
}

/**
 * The local-analysis permit (src/media.rs::MEDIA_JOB_LIMIT): one import decodes,
 * transcribes and reads frames at a time, however many runs were started.
 */
private val MEDIA_PERMIT = Semaphore(1)

private class LaneOutcome<T>(val value: T, val crashed: Boolean)

/**
 * Starts the audio and on-screen lanes side by side. An unticked or
 * unavailable channel never starts; a lane that stops unexpectedly contributes
 * a warning, not a failure (src/media.rs::lane_crashed).
 */
private suspend fun runLanes(
    lanes: ImportLanes,
    post: ImportedPost,
    options: ImportOptions,
    speechAvailable: Boolean,
): LaneAnalysis {
    val speechWarnings = mutableListOf<String>()
    val ocrWarnings = mutableListOf<String>()
    if (options.speech && !speechAvailable) speechWarnings += NO_SPEECH_MODEL
    val video = post.video
    val (speech, onScreen) = if (video == null) {
        LaneOutcome(emptyList<TranscriptSegment>(), crashed = false) to
            LaneOutcome(OnScreenTextReading(), crashed = false)
    } else {
        coroutineScope {
            val speechJob = if (options.speech && speechAvailable) {
                async {
                    lane("audio", speechWarnings, emptyList()) {
                        lanes.speech.transcribe(post.audioSource ?: video, speechWarnings)
                    }
                }
            } else {
                null
            }
            val ocrJob = if (options.onScreenText) {
                async {
                    lane("on-screen text", ocrWarnings, OnScreenTextReading()) {
                        lanes.onScreenText.read(video, post.durationSeconds, ocrWarnings)
                    }
                }
            } else {
                null
            }
            (speechJob?.await() ?: LaneOutcome(emptyList(), crashed = false)) to
                (ocrJob?.await() ?: LaneOutcome(OnScreenTextReading(), crashed = false))
        }
    }
    // Lane order makes the evidence deterministic whichever lane finished first.
    return LaneAnalysis(speech, onScreen, speechWarnings + ocrWarnings)
}

private class LaneAnalysis(
    val speech: LaneOutcome<List<TranscriptSegment>>,
    val onScreen: LaneOutcome<OnScreenTextReading>,
    val warnings: List<String>,
)

private suspend fun <T> lane(
    name: String,
    warnings: MutableList<String>,
    fallback: T,
    block: suspend () -> T,
): LaneOutcome<T> = try {
    LaneOutcome(block(), crashed = false)
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) {
    warnings += "The $name analysis stopped unexpectedly."
    LaneOutcome(fallback, crashed = true)
}

/** The three channel results, applied to the run in one update. */
private class ImportChannels(
    val caption: ImportChannel,
    val speech: ImportChannel,
    val onScreenText: ImportChannel,
)

private fun ImportRun.withChannels(channels: ImportChannels): ImportRun = copy(
    caption = channels.caption,
    speech = channels.speech,
    onScreenText = channels.onScreenText,
)

private fun captionChannel(options: ImportOptions, title: String, description: String): ImportChannel {
    if (!options.caption) return ImportChannel(ImportChannelState.Skipped, SKIPPED_DETAIL)
    val words = description.splitWhitespace().size
    return when {
        words > 0 -> ImportChannel(ImportChannelState.Found, plural(words, "word", "words"))
        title.trimUnicode().isNotEmpty() -> ImportChannel(ImportChannelState.Found, "Title only")
        else -> ImportChannel(ImportChannelState.None, "No caption")
    }
}

private fun speechChannel(
    options: ImportOptions,
    available: Boolean,
    hasVideo: Boolean,
    transcript: String,
    crashed: Boolean,
): ImportChannel {
    if (!options.speech || !available) return ImportChannel(ImportChannelState.Skipped, SKIPPED_DETAIL)
    if (!hasVideo) return ImportChannel(ImportChannelState.None, "No speech")
    if (crashed) return ImportChannel(ImportChannelState.None, NOT_READ_DETAIL)
    val words = transcript.splitWhitespace().size
    return if (words > 0) {
        ImportChannel(ImportChannelState.Found, plural(words, "word", "words"))
    } else {
        ImportChannel(ImportChannelState.None, "No speech")
    }
}

private fun ocrChannel(
    options: ImportOptions,
    hasVideo: Boolean,
    reading: OnScreenTextReading,
    crashed: Boolean,
): ImportChannel {
    if (!options.onScreenText) return ImportChannel(ImportChannelState.Skipped, SKIPPED_DETAIL)
    if (!hasVideo) return ImportChannel(ImportChannelState.None, "No text found")
    if (crashed) return ImportChannel(ImportChannelState.None, NOT_READ_DETAIL)
    // The server counts emitted cards, falling back to readings the collapse dropped.
    val cards = if (reading.snippets.isEmpty()) {
        reading.captures.count { it.cleaned != null }
    } else {
        reading.snippets.size
    }
    return if (cards > 0) {
        ImportChannel(ImportChannelState.Found, plural(cards, "card", "cards"))
    } else {
        ImportChannel(ImportChannelState.None, "No text found")
    }
}

private fun details(
    post: ImportedPost,
    transcript: String,
    reading: OnScreenTextReading,
): ImportDetails = ImportDetails(
    title = post.title,
    description = post.description,
    durationSeconds = post.durationSeconds,
    transcript = transcript,
    captures = reading.captures,
)

/** The transcript exactly as MediaEvidence.assemble joins it. */
private fun transcriptText(segments: List<TranscriptSegment>): String =
    segments.joinToString(" ") { it.text.trimUnicode() }

private fun plural(count: Int, one: String, many: String): String = "$count ${if (count == 1) one else many}"

private val AppError.needsSettings: Boolean
    get() = this is AppError.AiNotConfigured ||
        this is AppError.MediaCleanerNotConfigured ||
        this is AppError.AiLoginRefused

internal const val LOCAL_ANALYSIS_TIMEOUT_MILLIS: Long = MAX_MEDIA_JOB_SECONDS * 1_000
private const val LOCAL_ANALYSIS_DEADLINE = "The local media analysis deadline was reached."
private const val NO_EVIDENCE = "No recipe description, audio, or readable video text was found."
private const val TOOL_HINT = " Check the local media-tool configuration."
private const val NO_AUDIO = "No local audio transcript was available; the draft uses the description and OCR."
private const val NO_OCR =
    "No readable on-screen text was detected; the draft uses the description and audio."
private const val NO_SPEECH_MODEL =
    "Speech recognition is not installed; the speech channel was skipped."
private const val DISH_PHOTO_FAILURE = "The dish photos could not be stored."
