package com.reciperepository.app.work

import android.content.Context
import androidx.work.WorkManager
import kotlinx.coroutines.flow.first

/** The unique WorkManager name that means "the work for this stored job". */
fun generationWorkName(jobId: String): String = "generation-$jobId"

/** The unique WorkManager name that means "the work for this stored import run". */
fun importWorkName(runId: String): String = "import-$runId"

/**
 * Whether WorkManager still holds work for [name]. WorkManager may have started
 * this process just to run the work, so startup must not fail what it will
 * finish; only a job or run nothing is scheduled for is really orphaned.
 */
suspend fun isWorkScheduled(context: Context, name: String): Boolean {
    val workManager = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return false
    return workManager.getWorkInfosForUniqueWorkFlow(name).first().any { !it.state.isFinished }
}
