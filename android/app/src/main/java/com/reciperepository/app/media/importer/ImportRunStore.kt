package com.reciperepository.app.media.importer

import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.ImportRunEntity
import com.reciperepository.app.data.repo.DRAFT_HOURS
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.stamp
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/** Stores import runs as plain rows; the pipeline owns every state transition. */
internal class ImportRunStore(db: AppDatabase) {

    private val runs = db.importRunDao()

    suspend fun insert(run: ImportRun) {
        runs.insert(run.toEntity())
    }

    suspend fun find(id: String): ImportRun? = runs.find(id)?.toRun()

    /** Decoded off the collector's thread: details can hold tens of kilobytes of OCR text. */
    fun observe(id: String): Flow<ImportRun?> =
        runs.observe(id).map { it?.toRun() }.flowOn(Dispatchers.Default)

    suspend fun update(run: ImportRun) {
        runs.update(run.toEntity())
    }

    /** Imports expire like drafts: a day. */
    suspend fun prune(now: Instant = Instant.now()) {
        runs.deleteOlderThan(stamp(now.minus(Duration.ofHours(DRAFT_HOURS))))
    }

    /** Fails runs a process death orphaned, settling channels that never reported. */
    suspend fun failInterrupted(message: String) {
        val failedAt = stamp()
        for (entity in runs.running()) {
            runs.update(
                entity.toRun()
                    .settleUnread()
                    .copy(status = ImportStatus.Failed, errorMessage = message, updatedAt = failedAt)
                    .toEntity(),
            )
        }
    }
}

private fun ImportRun.toEntity() = ImportRunEntity(
    id = id,
    sourceUrl = sourceUrl,
    notes = notes,
    options = AppJson.encodeToString(options),
    stage = stage.db,
    status = status.db,
    captionState = caption.state.db,
    captionDetail = caption.detail,
    speechState = speech.state.db,
    speechDetail = speech.detail,
    ocrState = onScreenText.state.db,
    ocrDetail = onScreenText.detail,
    errorMessage = errorMessage,
    errorSettings = needsSettings,
    warnings = AppJson.encodeToString(warnings),
    details = AppJson.encodeToString(details),
    draftId = draftId,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

private fun ImportRunEntity.toRun() = ImportRun(
    id = id,
    sourceUrl = sourceUrl,
    notes = notes,
    options = decodeOr(options, ImportOptions()),
    stage = ImportStage.entries.firstOrNull { it.db == stage } ?: ImportStage.Extract,
    status = ImportStatus.entries.firstOrNull { it.db == status } ?: ImportStatus.Failed,
    caption = channel(captionState, captionDetail),
    speech = channel(speechState, speechDetail),
    onScreenText = channel(ocrState, ocrDetail),
    errorMessage = errorMessage,
    needsSettings = errorSettings,
    warnings = decodeOr(warnings, emptyList()),
    details = decodeOr(details, ImportDetails()),
    draftId = draftId,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

private fun channel(state: String, detail: String) = ImportChannel(
    ImportChannelState.entries.firstOrNull { it.db == state } ?: ImportChannelState.None,
    detail,
)

private inline fun <reified T> decodeOr(json: String, fallback: T): T =
    runCatching { AppJson.decodeFromString<T>(json) }.getOrDefault(fallback)
