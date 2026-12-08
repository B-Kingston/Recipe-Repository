package com.reciperepository.app.media.importer

import com.reciperepository.app.ai.flow.MediaCleaner
import com.reciperepository.app.ai.flow.RecipeGenerator
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.repo.DraftRepository
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.GENERIC_FAILURE
import com.reciperepository.app.domain.MAX_IMPORT_NOTES_CHARS
import com.reciperepository.app.domain.canonicalSocialUrl
import com.reciperepository.app.domain.charCount
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * The video import's one entry point: stores a run, schedules its worker, and
 * exposes the row the import page observes. Every stage runs in
 * [ImportPipeline]; the caller only ever sees [ImportRun]s.
 */
class VideoImporter internal constructor(
    db: AppDatabase,
    cacheDir: File,
    lanes: ImportLanes,
    /** Built on first use, so startup reconciliation never builds the AI clients or secrets. */
    cleaner: () -> MediaCleaner,
    generator: () -> RecipeGenerator,
    drafts: DraftRepository,
    private val schedule: suspend (runId: String) -> Unit,
    analysisTimeoutMillis: Long = LOCAL_ANALYSIS_TIMEOUT_MILLIS,
) {
    private val store = ImportRunStore(db)
    private val pipeline = ImportPipeline(
        store,
        cacheDir,
        lanes,
        cleaner,
        generator,
        drafts,
        analysisTimeoutMillis,
    )

    /** The run that holds the one local-analysis permit, for a queued run's notification. */
    internal val activeAnalysis: StateFlow<String?> = pipeline.activeAnalysis

    /**
     * Validates what the Add card sends and starts a run. The cleaner and the
     * AI setup are checked by their stages, so a missing login leaves a
     * failed run with its Settings hint instead of losing the request.
     */
    suspend fun start(url: String, notes: String, options: ImportOptions): String {
        if (notes.charCount() > MAX_IMPORT_NOTES_CHARS) {
            throw AppError.BadRequest(
                "Keep the text around the video link under $MAX_IMPORT_NOTES_CHARS characters.",
            )
        }
        if (!options.anySelected) {
            throw AppError.BadRequest(
                "Tick at least one source under Video options: caption, speech, or on-screen text.",
            )
        }
        val sourceUrl = canonicalSocialUrl(url).getOrElse { throw it }
        store.prune()
        val id = newId()
        val now = stamp()
        store.insert(
            ImportRun(
                id = id,
                sourceUrl = sourceUrl,
                notes = notes,
                options = options,
                stage = ImportStage.Extract,
                status = ImportStatus.Running,
                caption = initialChannel(options.caption, CAPTION_WAITING),
                speech = initialChannel(options.speech, SPEECH_WAITING),
                onScreenText = initialChannel(options.onScreenText, OCR_WAITING),
                errorMessage = "",
                needsSettings = false,
                warnings = emptyList(),
                details = ImportDetails(),
                draftId = null,
                createdAt = now,
                updatedAt = now,
            ),
        )
        try {
            schedule(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failToSchedule(id)
            throw AppError.Internal("The video import could not be scheduled.")
        }
        return id
    }

    fun observe(runId: String): Flow<ImportRun?> = store.observe(runId)

    /** The stored run, for the worker's notifications and its final state. */
    internal suspend fun find(runId: String): ImportRun? = store.find(runId)

    /** Starts a failed run over again from its stored URL, notes and options. */
    suspend fun retry(runId: String) {
        val run = store.find(runId) ?: throw AppError.NotFound()
        if (run.status != ImportStatus.Failed) return
        store.update(run.restarted(stamp()))
        try {
            schedule(runId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failToSchedule(runId)
            throw AppError.Internal("The video import could not be scheduled.")
        }
    }

    /** The worker's body; a failure is recorded on the run, never thrown. */
    internal suspend fun run(runId: String) = pipeline.run(runId)

    /**
     * Startup housekeeping: expired runs go, and a run a process death left
     * running either restarts (WorkManager still holds it) or fails.
     */
    internal suspend fun startUp(isScheduled: suspend (runId: String) -> Boolean) {
        store.prune()
        store.resumeOrFail(isScheduled, INTERRUPTED_MESSAGE)
    }

    private suspend fun failToSchedule(runId: String) {
        val run = store.find(runId) ?: return
        store.update(
            run.settleUnread().copy(
                status = ImportStatus.Failed,
                errorMessage = GENERIC_FAILURE,
                needsSettings = false,
                updatedAt = stamp(),
            ),
        )
    }

    private companion object {
        const val INTERRUPTED_MESSAGE = "The video import was interrupted. Try again."
    }
}
