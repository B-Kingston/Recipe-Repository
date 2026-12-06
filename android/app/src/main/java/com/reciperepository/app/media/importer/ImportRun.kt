package com.reciperepository.app.media.importer

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Which evidence channels the import form ticked (src/media.rs::MediaChannels).
 * An unticked channel never runs its stage; every one defaults on, as on the
 * server.
 */
@Serializable
data class ImportOptions(
    val caption: Boolean = true,
    val speech: Boolean = true,
    @SerialName("on_screen_text") val onScreenText: Boolean = true,
) {
    /** An import with every channel off would only download the page, so `start` refuses it. */
    val anySelected: Boolean get() = caption || speech || onScreenText
}

/** The import's three stages, in the order the progress page shows them. */
enum class ImportStage(val db: String) {
    Extract("extract"),
    Clean("clean"),
    Generate("generate"),
}

enum class ImportStatus(val db: String) {
    Running("running"),
    Failed("failed"),
    Done("done"),
}

/** How one evidence channel stands, using the server's import page states. */
enum class ImportChannelState(val db: String) {
    Waiting("waiting"),
    Found("found"),

    /** The channel ran and found nothing (or never reported once the run stopped). */
    None("none"),
    Skipped("skipped"),
}

/**
 * One channel's state and reader-facing detail ("42 words", "Skipped", "Not
 * read", …), worded as src/ai.rs::import_sources words them.
 */
data class ImportChannel(val state: ImportChannelState, val detail: String)

/** One OCR frame reading kept for the technical details: no frame image is stored. */
@Serializable
data class ImportCapture(
    val seconds: Long,
    val raw: String,
    /** The cleaned reading shown to the cook, or null when the frame gate rejected it. */
    val cleaned: String? = null,
)

/**
 * What each extraction stage produced, for the import page's technical
 * details (templates/media_import_run.html). The raw caption, transcript and
 * OCR text are kept; the video and its frames are not.
 */
@Serializable
data class ImportDetails(
    val title: String = "",
    val description: String = "",
    @SerialName("duration_seconds") val durationSeconds: Long? = null,
    val transcript: String = "",
    @SerialName("ocr_captures") val captures: List<ImportCapture> = emptyList(),
    @SerialName("cleaned_recipe_text") val cleanedRecipeText: String = "",
)

/**
 * One video import as the import page observes it. A run lives as long as a
 * draft (a day) and is pruned at startup; a worker updates the row at every
 * stage so a screen that comes back sees the same picture.
 */
data class ImportRun(
    val id: String,
    val sourceUrl: String,
    val notes: String,
    val options: ImportOptions,
    val stage: ImportStage,
    val status: ImportStatus,
    val caption: ImportChannel,
    val speech: ImportChannel,
    val onScreenText: ImportChannel,
    /** What the cook is told when the run stopped. */
    val errorMessage: String,
    /** The failure is fixed in Settings (a missing or refused AI login). */
    val needsSettings: Boolean,
    val warnings: List<String>,
    val details: ImportDetails,
    /** The generated draft, once the run is done. */
    val draftId: String?,
    val createdAt: String,
    val updatedAt: String,
)

/** The channel before its lane reports; an unticked box is skipped, not read. */
internal fun initialChannel(enabled: Boolean, waitingDetail: String): ImportChannel =
    if (enabled) {
        ImportChannel(ImportChannelState.Waiting, waitingDetail)
    } else {
        ImportChannel(ImportChannelState.Skipped, SKIPPED_DETAIL)
    }

/** A failed run's channels that never reported read "Not read", as the server's stopped page does. */
internal fun ImportRun.settleUnread(): ImportRun = copy(
    caption = caption.settled(),
    speech = speech.settled(),
    onScreenText = onScreenText.settled(),
)

private fun ImportChannel.settled(): ImportChannel =
    if (state == ImportChannelState.Waiting) ImportChannel(ImportChannelState.None, NOT_READ_DETAIL) else this

/** Retry keeps the run and its stored inputs but starts the stages over. */
internal fun ImportRun.restarted(now: String): ImportRun = copy(
    stage = ImportStage.Extract,
    status = ImportStatus.Running,
    caption = initialChannel(options.caption, CAPTION_WAITING),
    speech = initialChannel(options.speech, SPEECH_WAITING),
    onScreenText = initialChannel(options.onScreenText, OCR_WAITING),
    errorMessage = "",
    needsSettings = false,
    warnings = emptyList(),
    details = ImportDetails(),
    draftId = null,
    // A retry is a fresh attempt; the run gets its own day again.
    createdAt = now,
    updatedAt = now,
)

internal const val CAPTION_WAITING: String = "Reading…"
internal const val SPEECH_WAITING: String = "Listening…"
internal const val OCR_WAITING: String = "Reading frames…"
internal const val SKIPPED_DETAIL: String = "Skipped"
internal const val NOT_READ_DETAIL: String = "Not read"
