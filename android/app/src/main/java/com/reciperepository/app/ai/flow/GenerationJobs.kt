package com.reciperepository.app.ai.flow

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.reciperepository.app.RecipeApp
import com.reciperepository.app.data.db.AiJobDao
import com.reciperepository.app.data.db.AiJobEntity
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.repo.DataError
import com.reciperepository.app.data.repo.DraftRepository
import com.reciperepository.app.data.repo.toAppError
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.GENERIC_FAILURE
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.work.draftTitle
import com.reciperepository.app.work.generationWorkName
import com.reciperepository.app.work.trySetForeground
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** What a generation job came to (the ai_jobs.status column). */
enum class AiJobStatus(val db: String) {
    Pending("pending"),
    Done("done"),
    Failed("failed"),

    /** The AI setup or its login needs the cook's attention in Settings. */
    NeedsSettings("needs_settings"),
}

/** One background generation, as the Add-recipe screen observes it. */
data class AiJob(
    val id: String,
    val status: AiJobStatus,
    /** The generated draft, once done. */
    val draftId: String?,
    /** What the cook is told when it did not finish. */
    val error: String,
    val createdAt: String,
)

private const val KIND_GENERATE = "generate"
private const val KIND_ALTER = "alter"

private const val INTERRUPTED_MESSAGE = "The recipe generation was interrupted. Try again."

/**
 * Generation that outlives the screen that started it: the job row in Room
 * holds its input and state, and the worker only calls [run]. An alteration
 * carries the draft it changes and stores the new draft it produced.
 */
class GenerationJobs internal constructor(
    db: AppDatabase,
    /** Built on first run, so startup reconciliation never builds the AI clients or secrets. */
    private val generator: () -> RecipeGenerator,
    private val drafts: DraftRepository,
    private val schedule: suspend (jobId: String) -> Unit,
) {
    private val jobs: AiJobDao = db.aiJobDao()

    /** Refuses a prompt the Add room rejects, stores a pending job, and schedules it. */
    suspend fun start(prompt: String): String =
        enqueue(KIND_GENERATE, requireResearchPrompt(prompt), sourceDraftId = null)

    /** Refuses a missing draft or instruction, then schedules its alteration. */
    suspend fun alter(draftId: String, instruction: String): String {
        try {
            drafts.findDraft(draftId)
        } catch (e: DataError) {
            throw e.toAppError()
        }
        return enqueue(KIND_ALTER, requireAlterationInstruction(instruction), sourceDraftId = draftId)
    }

    fun observe(jobId: String): Flow<AiJob?> = jobs.observe(jobId).map { it?.toJob() }

    /** Runs the job and records its outcome; null when another run already settled it. */
    internal suspend fun run(jobId: String): AiJob? {
        val job = jobs.find(jobId) ?: return null
        if (job.status != AiJobStatus.Pending.db) return null
        try {
            val completed = when (job.kind) {
                KIND_ALTER -> generator().alter(job.sourceDraftId.orEmpty(), job.prompt)
                KIND_GENERATE -> generator().generate(job.prompt)
                else -> throw AppError.Internal("Unknown AI job kind.")
            }
            finish(jobId, AiJobStatus.Done, completed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError) {
            val needsSettings = e is AppError.AiNotConfigured || e is AppError.AiLoginRefused
            finish(jobId, if (needsSettings) AiJobStatus.NeedsSettings else AiJobStatus.Failed, error = e.userMessage)
        } catch (_: Exception) {
            finish(jobId, AiJobStatus.Failed, error = GENERIC_FAILURE)
        }
        return jobs.find(jobId)?.toJob()
    }

    /**
     * Jobs a process death left pending are failed only when WorkManager no
     * longer holds their work: it may have started this process to run one.
     */
    internal suspend fun startUp(isScheduled: suspend (jobId: String) -> Boolean) {
        for (job in jobs.pending()) {
            if (!isScheduled(job.id)) jobs.fail(job.id, INTERRUPTED_MESSAGE)
        }
    }

    private suspend fun enqueue(kind: String, prompt: String, sourceDraftId: String?): String {
        val id = newId()
        jobs.insert(
            AiJobEntity(
                id = id,
                kind = kind,
                status = AiJobStatus.Pending.db,
                prompt = prompt,
                sourceDraftId = sourceDraftId,
                draftId = null,
                error = "",
                createdAt = stamp(),
            ),
        )
        try {
            schedule(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            finish(id, AiJobStatus.Failed, error = GENERIC_FAILURE)
            throw AppError.Internal("The generation could not be scheduled.")
        }
        return id
    }

    private suspend fun finish(jobId: String, status: AiJobStatus, draftId: String? = null, error: String = "") {
        jobs.finish(jobId, status.db, draftId, error)
    }
}

internal fun AiJobEntity.toJob(): AiJob = AiJob(
    id = id,
    status = AiJobStatus.entries.firstOrNull { it.db == status } ?: AiJobStatus.Failed,
    draftId = draftId,
    error = error,
    createdAt = createdAt,
)

/**
 * Runs one stored generation. Expedited so it starts now, and foregrounded
 * with the app's progress notification so the cook can leave the screen.
 */
class GenerationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB_ID) ?: return Result.failure()
        val container = (applicationContext as RecipeApp).container
        val notifications = container.workNotifications
        trySetForeground(notifications.generationProgress(jobId))
        container.awaitStartUp()
        val jobs = container.generationJobs
        val finished = jobs.run(jobId) ?: return Result.success()
        notifications.generationFinished(finished, finished.draftId?.let { draftTitle(container.drafts, it) })
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val container = (applicationContext as RecipeApp).container
        return container.workNotifications.generationProgress(inputData.getString(KEY_JOB_ID).orEmpty())
    }

    companion object {
        private const val KEY_JOB_ID = "job_id"

        /** Schedules one job once the job row exists; a job is never run twice. */
        fun enqueue(context: Context, jobId: String) {
            val request = OneTimeWorkRequestBuilder<GenerationWorker>()
                .setInputData(workDataOf(KEY_JOB_ID to jobId))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(generationWorkName(jobId), ExistingWorkPolicy.KEEP, request)
        }
    }
}
