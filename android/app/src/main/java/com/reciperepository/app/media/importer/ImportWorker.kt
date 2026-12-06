package com.reciperepository.app.media.importer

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
import com.reciperepository.app.work.draftTitle
import com.reciperepository.app.work.importWorkName
import com.reciperepository.app.work.trySetForeground
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Runs one stored import. Expedited so it starts now, and foregrounded with
 * the run's own progress copy: downloading and analysing a video outlives the
 * screen that started it, and WorkManager requires a foreground service to
 * keep that work alive while the app is away.
 */
class ImportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val runId = inputData.getString(KEY_RUN_ID) ?: return Result.failure()
        val container = (applicationContext as RecipeApp).container
        val importer = container.videoImporter
        val notifications = container.workNotifications
        trySetForeground(notifications.importProgress(runId, null, waiting = false))
        // Startup may still be reconciling this run; a worker must not race it.
        container.awaitStartUp()
        val started = importer.find(runId)?.status == ImportStatus.Running
        return coroutineScope {
            val progress = launch {
                combine(importer.observe(runId), importer.activeAnalysis) { run, active -> run to active }
                    .distinctUntilChanged()
                    .collect { (run, active) ->
                        trySetForeground(
                            notifications.importProgress(
                                runId = runId,
                                run = run,
                                waiting = active != null && active != runId,
                            ),
                        )
                    }
            }
            try {
                importer.run(runId)
            } finally {
                progress.cancel()
            }
            val finished = importer.find(runId)
            if (started && finished != null) {
                notifications.importFinished(finished, finished.draftId?.let { draftTitle(container.drafts, it) })
            }
            Result.success()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val container = (applicationContext as RecipeApp).container
        val runId = inputData.getString(KEY_RUN_ID).orEmpty()
        val active = container.videoImporter.activeAnalysis.value
        return container.workNotifications.importProgress(
            runId = runId,
            run = container.videoImporter.find(runId),
            waiting = active != null && active != runId,
        )
    }

    companion object {
        private const val KEY_RUN_ID = "run_id"

        /** Schedules one run; a retry replaces the finished attempt under the same name. */
        fun enqueue(context: Context, runId: String) {
            val request = OneTimeWorkRequestBuilder<ImportWorker>()
                .setInputData(workDataOf(KEY_RUN_ID to runId))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(importWorkName(runId), ExistingWorkPolicy.REPLACE, request)
        }
    }
}
