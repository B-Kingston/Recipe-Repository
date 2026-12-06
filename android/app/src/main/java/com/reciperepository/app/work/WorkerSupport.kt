package com.reciperepository.app.work

import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import com.reciperepository.app.data.repo.DraftRepository
import kotlinx.coroutines.CancellationException

/**
 * Promotion to a foreground service is best effort: a background start may be
 * refused, and a refused notification must never stop work that is already
 * running.
 */
internal suspend fun CoroutineWorker.trySetForeground(info: ForegroundInfo) {
    try {
        setForeground(info)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // The work continues as an ordinary background job.
    }
}

/** The title a ready notification shows; null when the draft has already expired or been saved. */
internal suspend fun draftTitle(drafts: DraftRepository, draftId: String): String? = try {
    drafts.findDraft(draftId).recipe.title
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}
