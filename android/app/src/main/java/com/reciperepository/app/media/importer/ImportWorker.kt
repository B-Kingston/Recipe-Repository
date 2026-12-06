package com.reciperepository.app.media.importer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.reciperepository.app.RecipeApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
        val importer = (applicationContext as RecipeApp).container.videoImporter
        return coroutineScope {
            val progress = launch {
                importer.observe(runId)
                    .map(::progressCopy)
                    .distinctUntilChanged()
                    .collect { copy ->
                        try {
                            setForeground(foregroundInfo(copy))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // A notification the system refuses must not stop the import.
                        }
                    }
            }
            try {
                importer.run(runId)
                Result.success()
            } finally {
                progress.cancel()
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("Starting…")

    private fun foregroundInfo(copy: String): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Video import", NotificationManager.IMPORTANCE_LOW),
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle("Importing a recipe")
            .setContentText(copy)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return ForegroundInfo(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    companion object {
        private const val KEY_RUN_ID = "run_id"
        private const val CHANNEL_ID = "video-import"
        private const val NOTIFICATION_ID = 2

        /** Schedules one run; unique per run so a retry cannot start it twice. */
        fun enqueue(context: Context, runId: String) {
            val request = OneTimeWorkRequestBuilder<ImportWorker>()
                .setInputData(workDataOf(KEY_RUN_ID to runId))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("import-$runId", ExistingWorkPolicy.KEEP, request)
        }
    }
}

/** The import page's progress copy (web/src/import-run.ts) for the notification. */
private fun progressCopy(run: ImportRun?): String = when {
    run == null -> "Starting…"
    run.status == ImportStatus.Done -> "Your recipe is ready."
    run.status == ImportStatus.Failed -> "Import stopped."
    run.stage == ImportStage.Extract -> "Watching the video…"
    run.stage == ImportStage.Clean -> "Picking out the recipe…"
    else -> "Writing the draft…"
}
