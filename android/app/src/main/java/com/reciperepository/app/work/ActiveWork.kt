package com.reciperepository.app.work

import com.reciperepository.app.ai.flow.AiJob
import com.reciperepository.app.ai.flow.AiJobStatus
import com.reciperepository.app.ai.flow.toJob
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.repo.DRAFT_HOURS
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.media.importer.ImportRun
import com.reciperepository.app.media.importer.ImportStage
import com.reciperepository.app.media.importer.ImportStatus
import com.reciperepository.app.media.importer.toRun
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

/** Work the cook can see from the library: what is running, and what landed unseen. */
sealed interface ActiveItem {
    val id: String
    val createdAt: String
    val destination: WorkDestination
    val finished: Boolean
    val failed: Boolean

    data class Generation(
        val jobId: String,
        val status: AiJobStatus,
        val draftId: String?,
        val error: String,
        override val createdAt: String,
    ) : ActiveItem {
        override val id: String get() = jobId
        override val finished: Boolean get() = status != AiJobStatus.Pending
        override val failed: Boolean get() = status == AiJobStatus.Failed || status == AiJobStatus.NeedsSettings
        override val destination: WorkDestination
            get() = if (status == AiJobStatus.Done && draftId != null) {
                WorkDestination.Draft(draftId)
            } else {
                WorkDestination.AddRecipe(jobId)
            }
    }

    data class Import(
        val runId: String,
        val status: ImportStatus,
        val stage: ImportStage,
        val draftId: String?,
        val error: String,
        override val createdAt: String,
        val updatedAt: String,
    ) : ActiveItem {
        override val id: String get() = runId
        override val finished: Boolean get() = status != ImportStatus.Running
        override val failed: Boolean get() = status == ImportStatus.Failed
        override val destination: WorkDestination
            get() = if (status == ImportStatus.Done && draftId != null) {
                WorkDestination.Draft(draftId)
            } else {
                WorkDestination.ImportRun(runId)
            }
    }
}

/**
 * The library's view of background work: running generations and imports,
 * plus finished ones the cook has not opened yet. A finished item older than
 * its draft could not lead anywhere, so the window matches the draft's day.
 */
class ActiveWork(
    private val db: AppDatabase,
    private val acknowledgements: WorkAcknowledgements,
    private val notifications: WorkNotifications,
) {
    fun observe(): Flow<List<ActiveItem>> {
        val since = stamp(Instant.now().minus(Duration.ofHours(DRAFT_HOURS)))
        return combine(
            db.aiJobDao().observeSince(since),
            db.importRunDao().observeSince(since),
            acknowledgements.seen,
        ) { jobs, runs, seen ->
            (jobs.map { it.toJob().toActive() } + runs.map { it.toRun().toActive() })
                .filter { !it.finished || it.ackKey !in seen }
                .sortedByDescending { it.createdAt }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }

    /** Opening a finished item settles it; a running one keeps running. */
    suspend fun markSeen(item: ActiveItem) {
        if (item.finished) acknowledge(item.ackKey, item.id)
    }

    /** Opening a draft from anywhere settles every job or run that produced it. */
    suspend fun draftOpened(draftId: String) {
        db.aiJobDao().findByDraft(draftId).forEach {
            acknowledge(jobAckKey(it.id, it.createdAt), it.id)
        }
        db.importRunDao().findByDraft(draftId).forEach {
            acknowledge(runAckKey(it.id, it.updatedAt), it.id)
        }
    }

    private suspend fun acknowledge(key: String, workId: String) {
        acknowledgements.markSeen(key)
        notifications.clearFinished(workId)
    }
}

private fun AiJob.toActive(): ActiveItem.Generation = ActiveItem.Generation(
    jobId = id,
    status = status,
    draftId = draftId,
    error = error,
    createdAt = createdAt,
)

private fun ImportRun.toActive(): ActiveItem.Import = ActiveItem.Import(
    runId = id,
    status = status,
    stage = stage,
    draftId = draftId,
    error = errorMessage,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

/*
 * An acknowledgement names the state that was opened, not just the row: a
 * retried run finishes with a new stamp and must show up again, while the
 * result the cook already read stays settled.
 */
private fun jobAckKey(id: String, createdAt: String): String = "job:$id@$createdAt"

private fun runAckKey(id: String, updatedAt: String): String = "run:$id@$updatedAt"

private val ActiveItem.ackKey: String
    get() = when (this) {
        is ActiveItem.Generation -> jobAckKey(jobId, createdAt)
        is ActiveItem.Import -> runAckKey(runId, updatedAt)
    }
