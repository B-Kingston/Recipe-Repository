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
import kotlinx.coroutines.withTimeout

/**
 * Runs one stored import: extract (caption, speech and on-screen lanes in
 * parallel, then dish photos), clean, generate, and store the photos on the
 * draft. Port of src/ai.rs::run_media_import with src/media.rs's lane rules:
 * a lane that fails contributes a warning, never a failed import.
 */
internal class ImportPipeline(
    private val store: ImportRunStore,
    private val cacheDir: File,
    private val lanes: ImportLanes,
    private val cleaner: MediaCleaner,
    private val generator: RecipeGenerator,
    private val drafts: DraftRepository,
) {

    suspend fun run(runId: String) {
        val stored = store.find(runId) ?: return
        if (stored.status != ImportStatus.Running) return
        try {
            withTimeout(IMPORT_TIMEOUT_MILLIS) { execute(stored) }
        } catch (e: TimeoutCancellationException) {
            fail(runId, IMPORT_TOO_LONG_MESSAGE)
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
        val extracted = MediaWorkDir.open(cacheDir, stored.id).use { workDir -> extract(state, workDir.dir) }

        state.update { it.copy(stage = ImportStage.Clean) }
        val cleaned = cleaner.clean(extracted.evidence)
        state.update { it.copy(details = it.details.copy(cleanedRecipeText = cleaned.cleanedRecipeText)) }

        state.update { it.copy(stage = ImportStage.Generate) }
        val draftId = generator.generate(prompt = "", evidence = cleaned, notes = state.current.notes)
        state.update { it.copy(draftId = draftId) }
        storePhotos(draftId, extracted.photos, state)
        state.update { it.copy(status = ImportStatus.Done) }
    }

    /** Extraction and dish photos stay inside the work directory and the media deadline. */
    private suspend fun extract(state: RunState, workDir: File): Extracted {
        val options = state.current.options
        val warnings = mutableListOf<String>()
        val post = lanes.caption.fetch(state.current.sourceUrl, options.caption, workDir, warnings)
        state.update {
            it.copy(
                caption = captionChannel(options, post.title, post.description),
                details = details(post, transcript = "", OnScreenTextReading()),
            )
        }
        if (post.durationSeconds != null && post.durationSeconds > MAX_MEDIA_SECONDS) {
            warnings += "The video is ${post.durationSeconds} seconds long; local analysis is limited " +
                "to the first $MAX_MEDIA_SECONDS seconds."
        }

        val speechWarnings = mutableListOf<String>()
        val ocrWarnings = mutableListOf<String>()
        val speechAvailable = options.speech && lanes.speech.isAvailable()
        if (options.speech && !speechAvailable) speechWarnings += NO_SPEECH_MODEL
        var speech = LaneOutcome(emptyList<TranscriptSegment>(), crashed = false)
        var onScreen = LaneOutcome(OnScreenTextReading(), crashed = false)
        val video = post.video
        if (video != null) {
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
                            lanes.onScreenText.read(video, ocrWarnings)
                        }
                    }
                } else {
                    null
                }
                speech = speechJob?.await() ?: LaneOutcome(emptyList(), crashed = false)
                onScreen = ocrJob?.await() ?: LaneOutcome(OnScreenTextReading(), crashed = false)
            }
        }
        // Lane order makes the evidence deterministic whichever lane finished first.
        warnings += speechWarnings
        warnings += ocrWarnings

        val transcriptText = transcriptText(speech.value)
        if (post.description.trimUnicode().isEmpty() &&
            transcriptText.trimUnicode().isEmpty() &&
            onScreen.value.snippets.isEmpty()
        ) {
            val message = if (warnings.isEmpty()) NO_EVIDENCE else NO_EVIDENCE + TOOL_HINT
            val channels = channels(
                options,
                post,
                transcriptText,
                speechAvailable,
                video != null,
                speech.crashed,
                onScreen.value,
                onScreen.crashed,
            )
            state.update {
                it.copy(
                    caption = channels.caption,
                    speech = channels.speech,
                    onScreenText = channels.onScreenText,
                    details = details(post, transcriptText, onScreen.value),
                    warnings = warnings.toList(),
                )
            }
            throw AppError.BadRequest(message)
        }
        if (options.speech && speechAvailable && transcriptText.trimUnicode().isEmpty()) warnings += NO_AUDIO
        if (options.onScreenText && onScreen.value.snippets.isEmpty()) warnings += NO_OCR

        val evidence = MediaEvidence.assemble(
            sourceUrl = state.current.sourceUrl,
            title = post.title,
            description = post.description,
            durationSeconds = post.durationSeconds,
            transcriptSegments = speech.value,
            ocr = onScreen.value.snippets,
            warnings = warnings.toList(),
        )
        val channels = channels(
            options,
            post,
            evidence.audioTranscript,
            speechAvailable,
            video != null,
            speech.crashed,
            onScreen.value,
            onScreen.crashed,
        )
        state.update {
            it.copy(
                caption = channels.caption,
                speech = channels.speech,
                onScreenText = channels.onScreenText,
                details = details(post, evidence.audioTranscript, onScreen.value),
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

private class LaneOutcome<T>(val value: T, val crashed: Boolean)

/** A lane that stops unexpectedly contributes no evidence, only a warning (src/media.rs::lane_crashed). */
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

private data class ImportChannels(
    val caption: ImportChannel,
    val speech: ImportChannel,
    val onScreenText: ImportChannel,
)

private fun channels(
    options: ImportOptions,
    post: ImportedPost,
    transcript: String,
    speechAvailable: Boolean,
    hasVideo: Boolean,
    speechCrashed: Boolean,
    reading: OnScreenTextReading,
    ocrCrashed: Boolean,
): ImportChannels = ImportChannels(
    caption = captionChannel(options, post.title, post.description),
    speech = speechChannel(options, speechAvailable, hasVideo, transcript, speechCrashed),
    onScreenText = ocrChannel(options, hasVideo, reading, ocrCrashed),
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

private const val IMPORT_TIMEOUT_MILLIS = MAX_MEDIA_JOB_SECONDS * 1_000
private const val IMPORT_TOO_LONG_MESSAGE = "The video import took too long. Try again."
private const val NO_EVIDENCE = "No recipe description, audio, or readable video text was found."
private const val TOOL_HINT = " Check the local media-tool configuration."
private const val NO_AUDIO = "No local audio transcript was available; the draft uses the description and OCR."
private const val NO_OCR =
    "No readable on-screen text was detected; the draft uses the description and audio."
private const val NO_SPEECH_MODEL =
    "Speech recognition is not installed; the speech channel was skipped."
private const val DISH_PHOTO_FAILURE = "The dish photos could not be stored."
