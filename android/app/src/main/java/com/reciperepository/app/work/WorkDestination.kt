package com.reciperepository.app.work

import android.content.Intent

/**
 * Where tapping running or finished background work takes the cook. It is
 * small and typed so a notification intent carries no navigation strings.
 */
sealed interface WorkDestination {
    data class ImportRun(val runId: String) : WorkDestination

    data class Draft(val draftId: String) : WorkDestination

    /** A generation still waiting for a draft; [jobId] names the job to resume. */
    data class AddRecipe(val jobId: String) : WorkDestination
}

private const val EXTRA_KIND = "com.reciperepository.app.work.destination"
private const val EXTRA_ID = "com.reciperepository.app.work.destination_id"

internal fun Intent.putWorkDestination(destination: WorkDestination): Intent = apply {
    val (kind, id) = when (destination) {
        is WorkDestination.ImportRun -> "import" to destination.runId
        is WorkDestination.Draft -> "draft" to destination.draftId
        is WorkDestination.AddRecipe -> "add" to destination.jobId
    }
    putExtra(EXTRA_KIND, kind)
    putExtra(EXTRA_ID, id)
}

/**
 * The destination this intent carries, removing it so a recreated activity
 * does not reopen the screen the cook has already left.
 */
fun Intent.takeWorkDestination(): WorkDestination? = workDestination()?.also {
    removeExtra(EXTRA_KIND)
    removeExtra(EXTRA_ID)
}

/** The destination this intent carries, without consuming it. */
fun Intent.workDestination(): WorkDestination? {
    val kind = getStringExtra(EXTRA_KIND) ?: return null
    val id = getStringExtra(EXTRA_ID).orEmpty()
    return when (kind) {
        "import" -> WorkDestination.ImportRun(id)
        "draft" -> WorkDestination.Draft(id)
        "add" -> WorkDestination.AddRecipe(id)
        else -> null
    }
}
