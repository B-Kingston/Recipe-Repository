package com.reciperepository.app.ui.importrun

import com.reciperepository.app.media.importer.ImportChannel
import com.reciperepository.app.media.importer.ImportChannelState
import com.reciperepository.app.media.importer.ImportRun
import com.reciperepository.app.media.importer.ImportStage
import com.reciperepository.app.media.importer.ImportStatus

/** How one stage of the import track reads: finished, under way, or not started. */
internal enum class ImportStep { Waiting, Working, Done }

/** The import page's header, as templates/media_import_run.html words it. */
internal enum class ImportHeader { Running, Ready, Stopped }

/** The progress card's status word; the server's script names the active lane by name. */
internal enum class ImportProgressWord { Watching, Cleaning, Drafting, Ready, Stopped }

/** Whether a technical-details stage has run, still waits, or was never selected. */
internal enum class DetailState { Done, Waiting, Skipped }

private val STAGES = listOf(ImportStage.Extract, ImportStage.Clean, ImportStage.Generate)

internal fun ImportRun.header(): ImportHeader = when {
    draftId != null -> ImportHeader.Ready
    status == ImportStatus.Failed -> ImportHeader.Stopped
    else -> ImportHeader.Running
}

/** Done runs fill every segment; otherwise the current stage is the pale active one. */
internal fun ImportRun.stageSteps(): List<ImportStep> {
    if (status == ImportStatus.Done || draftId != null) return STAGES.map { ImportStep.Done }
    val current = STAGES.indexOf(stage).coerceAtLeast(0)
    return STAGES.indices.map { index ->
        when {
            index < current -> ImportStep.Done
            index == current -> ImportStep.Working
            else -> ImportStep.Waiting
        }
    }
}

internal fun ImportRun.progressWord(): ImportProgressWord = when {
    draftId != null || status == ImportStatus.Done -> ImportProgressWord.Ready
    status == ImportStatus.Failed -> ImportProgressWord.Stopped
    stage == ImportStage.Clean -> ImportProgressWord.Cleaning
    stage == ImportStage.Generate -> ImportProgressWord.Drafting
    else -> ImportProgressWord.Watching
}

internal fun ImportRun.captionDetailState(): DetailState =
    detailState(options.caption, caption)

internal fun ImportRun.speechDetailState(): DetailState =
    detailState(options.speech, speech)

internal fun ImportRun.onScreenTextDetailState(): DetailState =
    detailState(options.onScreenText, onScreenText)

internal fun ImportRun.cleanerDetailState(): DetailState =
    if (details.cleanedRecipeText.isNotEmpty()) DetailState.Done else DetailState.Waiting

internal fun ImportRun.draftDetailState(): DetailState =
    if (draftId != null) DetailState.Done else DetailState.Waiting

/** A channel that stopped waiting has reported, whether or not it found anything. */
private fun detailState(enabled: Boolean, channel: ImportChannel): DetailState = when {
    !enabled -> DetailState.Skipped
    channel.state == ImportChannelState.Waiting -> DetailState.Waiting
    else -> DetailState.Done
}
