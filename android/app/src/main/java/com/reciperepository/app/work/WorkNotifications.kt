package com.reciperepository.app.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.ForegroundInfo
import com.reciperepository.app.MainActivity
import com.reciperepository.app.R
import com.reciperepository.app.ai.flow.AiJob
import com.reciperepository.app.ai.flow.AiJobStatus
import com.reciperepository.app.domain.GENERIC_FAILURE
import com.reciperepository.app.media.importer.ImportRun
import com.reciperepository.app.media.importer.ImportStage
import com.reciperepository.app.media.importer.ImportStatus

internal const val PROGRESS_CHANNEL = "recipe-progress"
internal const val READY_CHANNEL = "recipe-ready"

/** The import page's stage copy (web/src/import-run.ts), shared with the library strip. */
@get:StringRes
internal val ImportStage.copyRes: Int
    get() = when (this) {
        ImportStage.Extract -> R.string.work_import_stage_extract
        ImportStage.Clean -> R.string.work_import_stage_clean
        ImportStage.Generate -> R.string.work_import_stage_generate
    }

/** One third per stage, short of full until the draft exists. */
internal val ImportStage.progressPercent: Int
    get() = when (this) {
        ImportStage.Extract -> 33
        ImportStage.Clean -> 66
        ImportStage.Generate -> 95
    }

/**
 * The one place background work talks to the cook: an ongoing progress
 * notification while it runs and one when it lands, each opening the screen
 * that shows it. A refused POST_NOTIFICATIONS only makes all of this silent;
 * the work itself never notices.
 */
class WorkNotifications(
    private val context: Context,
    private val appVisible: () -> Boolean = {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    },
) {
    private val manager: NotificationManager
        get() = context.getSystemService(NotificationManager::class.java)

    /** Indeterminate: a generation has no stages the cook can see. */
    fun generationProgress(jobId: String): ForegroundInfo {
        ensureChannels()
        return ForegroundInfo(
            foregroundId(jobId),
            NotificationCompat.Builder(context, PROGRESS_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.work_generation_running))
                .setContentIntent(contentIntent(WorkDestination.AddRecipe(jobId), foregroundId(jobId)))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setProgress(0, 0, true)
                .build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    /**
     * Determinate by the import's three stages; [run] is null before the row
     * can be read, and [waiting] is the one local-analysis slot being held by
     * another run, which the notification names instead of faking progress.
     */
    fun importProgress(runId: String, run: ImportRun?, waiting: Boolean): ForegroundInfo {
        ensureChannels()
        val queued = waiting && run?.status == ImportStatus.Running
        val percent = when {
            queued || run == null -> null
            run.status == ImportStatus.Done -> 100
            else -> run.stage.progressPercent
        }
        val notification = NotificationCompat.Builder(context, PROGRESS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.work_importing))
            .setContentText(if (queued) context.getString(R.string.work_import_waiting) else progressCopy(run))
            .setContentIntent(contentIntent(WorkDestination.ImportRun(runId), foregroundId(runId)))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .apply {
                if (percent == null) setProgress(0, 0, true) else setProgress(100, percent, false)
            }
            .build()
        return ForegroundInfo(foregroundId(runId), notification, importForegroundType)
    }

    /** Posts "Your recipe is ready" only when the screen that shows it is not already visible. */
    fun generationFinished(job: AiJob, draftTitle: String?) {
        when (job.status) {
            AiJobStatus.Done -> job.draftId?.let { draftId -> recipeReady(job.id, draftId, draftTitle) }
            AiJobStatus.Failed, AiJobStatus.NeedsSettings -> stopped(
                job.id,
                context.getString(R.string.work_generation_stopped),
                job.error.ifBlank { GENERIC_FAILURE },
                WorkDestination.AddRecipe(job.id),
            )
            AiJobStatus.Pending -> Unit
        }
    }

    fun importFinished(run: ImportRun, draftTitle: String?) {
        when (run.status) {
            ImportStatus.Done -> run.draftId?.let { draftId -> recipeReady(run.id, draftId, draftTitle) }
            ImportStatus.Failed -> stopped(
                run.id,
                context.getString(R.string.work_import_stopped),
                run.errorMessage.ifBlank { GENERIC_FAILURE },
                WorkDestination.ImportRun(run.id),
            )
            ImportStatus.Running -> Unit
        }
    }

    /** Drops a finished notification once its draft is open or its strip item dismissed. */
    fun clearFinished(workId: String) {
        manager.cancel(finishedId(workId))
    }

    private fun recipeReady(workId: String, draftId: String, draftTitle: String?) {
        if (appVisible()) return
        val text = draftTitle ?: context.getString(R.string.work_ready_fallback)
        post(
            finishedId(workId),
            finishedNotification(workId, context.getString(R.string.work_ready_title), text, WorkDestination.Draft(draftId)),
        )
    }

    private fun stopped(workId: String, title: String, message: String, destination: WorkDestination) {
        if (appVisible()) return
        post(finishedId(workId), finishedNotification(workId, title, message, destination))
    }

    private fun finishedNotification(
        workId: String,
        title: String,
        text: String,
        destination: WorkDestination,
    ): Notification {
        ensureChannels()
        return NotificationCompat.Builder(context, READY_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent(destination, finishedId(workId)))
            .setAutoCancel(true)
            .build()
    }

    private fun progressCopy(run: ImportRun?): String = when {
        run == null -> context.getString(R.string.work_import_starting)
        run.status == ImportStatus.Done -> context.getString(R.string.work_import_done)
        run.status == ImportStatus.Failed -> context.getString(R.string.work_import_failed)
        else -> context.getString(run.stage.copyRes)
    }

    private fun contentIntent(destination: WorkDestination, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            Intent(context, MainActivity::class.java).putWorkDestination(destination),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun ensureChannels() {
        manager.createNotificationChannel(
            NotificationChannel(
                PROGRESS_CHANNEL,
                context.getString(R.string.work_channel_progress),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        manager.createNotificationChannel(
            NotificationChannel(
                READY_CHANNEL,
                context.getString(R.string.work_channel_ready),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
    }

    private fun post(id: Int, notification: Notification) {
        try {
            manager.notify(id, notification)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS refused: the work goes on without a notification.
        }
    }

    private fun foregroundId(workId: String): Int = "progress:$workId".hashCode()

    private fun finishedId(workId: String): Int = "finished:$workId".hashCode()

    /**
     * Android 15 has a foreground service type for media processing; below it
     * the closest declared type is data sync. Both need declaring in the
     * manifest or starting the service throws.
     */
    private val importForegroundType: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
}
