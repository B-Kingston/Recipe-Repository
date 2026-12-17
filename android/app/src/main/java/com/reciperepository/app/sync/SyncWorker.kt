package com.reciperepository.app.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.reciperepository.app.RecipeApp
import java.util.concurrent.TimeUnit

/**
 * Runs one sync pass under WorkManager: the 15-minute periodic job and the
 * one-shot jobs (5 s after a local change, or immediately after app resume,
 * a live message, or Sync now).
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as RecipeApp).container
        container.awaitStartUp()
        container.syncEngine.syncNow()
        return Result.success()
    }

    companion object {
        const val PERIODIC_NAME = "sync-periodic"
        const val ONESHOT_NAME = "sync-oneshot"
        private const val LOCAL_CHANGE_DELAY_MS = 5_000L

        private fun workManager(context: Context): WorkManager? =
            runCatching { WorkManager.getInstance(context) }.getOrNull()

        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).build()
            workManager(context)?.enqueueUniquePeriodicWork(
                PERIODIC_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun cancelPeriodic(context: Context) {
            workManager(context)?.cancelUniqueWork(PERIODIC_NAME)
        }

        fun requestNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            workManager(context)?.enqueueUniqueWork(ONESHOT_NAME, ExistingWorkPolicy.REPLACE, request)
        }

        fun requestDebounced(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setInitialDelay(LOCAL_CHANGE_DELAY_MS, TimeUnit.MILLISECONDS)
                .build()
            workManager(context)?.enqueueUniqueWork(ONESHOT_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
