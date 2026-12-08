package com.reciperepository.app.ui.draft

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.ai.flow.AiJobStatus
import com.reciperepository.app.ai.flow.GenerationJobs
import com.reciperepository.app.data.repo.DataError
import com.reciperepository.app.data.repo.DraftRepository
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.GENERIC_FAILURE
import com.reciperepository.app.domain.GeneratedRecipe
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.trimUnicode
import com.reciperepository.app.media.evidence.MediaEvidence
import com.reciperepository.app.ui.userMessage
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString

/** What the draft review shows. */
sealed interface DraftUiState {
    data object Loading : DraftUiState

    /** The draft expired, was saved, or never existed (the server's draft_expired page). */
    data object Expired : DraftUiState

    data class Failed(val message: String) : DraftUiState

    data class Ready(
        val draft: DraftContent,
        /** The candidate index the cook picked; null saves the draft without a dish photo. */
        val selectedCandidate: Int? = null,
        val instruction: String = "",
        val work: DraftWork? = null,
        val confirmDiscard: Boolean = false,
        val alterError: DraftAlterError? = null,
        val departure: DraftDeparture? = null,
        val notice: String? = null,
    ) : DraftUiState
}

/** The generated recipe a draft holds, with the evidence the import collected. */
data class DraftContent(
    val recipe: GeneratedRecipe,
    val sources: List<Source>,
    val candidates: List<DraftCandidate>,
    val evidence: MediaEvidence?,
)

/** One dish-photo candidate, [seconds] into the source video. */
data class DraftCandidate(val index: Int, val seconds: Long, val photo: File)

/** The one write a draft runs at a time. */
sealed interface DraftWork {
    data object Saving : DraftWork
    data object Discarding : DraftWork
    data object Altering : DraftWork
}

/** The alteration's failure; [needsSettings] offers the way to the AI setup. */
data class DraftAlterError(val message: String, val needsSettings: Boolean)

/** Where the screen goes once a write finishes; the nav host performs it. */
sealed interface DraftDeparture {
    data class Saved(val recipeId: String) : DraftDeparture
    data class Altered(val draftId: String) : DraftDeparture
    data object Discarded : DraftDeparture
}

/** Whether another write may start and the draft's buttons stay enabled. */
internal fun DraftUiState.Ready.idle(): Boolean = work == null && departure == null

/**
 * The draft review: the generated recipe, its dish-photo candidates, saving it
 * as a new recipe, discarding it, and altering it into a new draft. Ported from
 * src/ai.rs's draft handlers: applying consumes the draft in one transaction,
 * and an alteration leaves this draft untouched for the cook.
 */
internal class DraftViewModel(
    private val draftId: String,
    private val drafts: DraftRepository,
    private val images: ImageStore,
    private val jobs: GenerationJobs,
) : ViewModel() {

    private val _state = MutableStateFlow<DraftUiState>(DraftUiState.Loading)
    val state: StateFlow<DraftUiState> = _state.asStateFlow()

    init {
        load()
    }

    fun retry() {
        if (_state.value is DraftUiState.Failed) load()
    }

    fun selectCandidate(index: Int) = updateReady { ready ->
        if (ready.idle()) ready.copy(selectedCandidate = index) else ready
    }

    fun updateInstruction(text: String) = updateReady { ready ->
        if (ready.idle()) ready.copy(instruction = text) else ready
    }

    fun save() {
        val ready = idleReady() ?: return
        updateReady { it.copy(work = DraftWork.Saving, notice = null) }
        viewModelScope.launch {
            try {
                val recipeId = drafts.applyDraft(draftId, ready.selectedCandidate)
                updateReady { it.copy(work = null, departure = DraftDeparture.Saved(recipeId)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                failWrite(error)
            }
        }
    }

    fun requestDiscard() = updateReady { ready ->
        if (ready.idle()) ready.copy(confirmDiscard = true) else ready
    }

    fun dismissDiscard() = updateReady { it.copy(confirmDiscard = false) }

    fun confirmDiscard() {
        val ready = idleReady() ?: return
        if (!ready.confirmDiscard) return
        updateReady { it.copy(confirmDiscard = false, work = DraftWork.Discarding, notice = null) }
        viewModelScope.launch {
            try {
                drafts.cancel(draftId)
                updateReady { it.copy(work = null, departure = DraftDeparture.Discarded) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                failWrite(error)
            }
        }
    }

    fun alter() {
        val ready = idleReady() ?: return
        updateReady { it.copy(work = DraftWork.Altering, alterError = null) }
        viewModelScope.launch {
            val jobId = try {
                jobs.alter(draftId, ready.instruction)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                alterationFailed(error.userMessage(), needsSettings = false)
                return@launch
            }
            val job = jobs.observe(jobId).filterNotNull().first { it.status != AiJobStatus.Pending }
            when (job.status) {
                AiJobStatus.Done -> {
                    val newDraft = job.draftId
                    if (newDraft == null) {
                        alterationFailed(GENERIC_FAILURE, needsSettings = false)
                    } else {
                        updateReady {
                            it.copy(work = null, departure = DraftDeparture.Altered(newDraft))
                        }
                    }
                }

                AiJobStatus.NeedsSettings -> alterationFailed(job.error, needsSettings = true)
                else -> alterationFailed(job.error, needsSettings = false)
            }
        }
    }

    fun noticeShown() = updateReady { it.copy(notice = null) }

    private fun load() {
        viewModelScope.launch {
            _state.value = DraftUiState.Loading
            try {
                val draft = drafts.findDraft(draftId)
                val candidates = drafts.thumbnails(draftId).mapNotNull { thumbnail ->
                    images.file(thumbnail.imagePath)?.let { photo ->
                        DraftCandidate(thumbnail.index, thumbnail.seconds, photo)
                    }
                }
                _state.value = DraftUiState.Ready(
                    draft = DraftContent(
                        recipe = draft.recipe,
                        sources = draft.sources,
                        candidates = candidates,
                        evidence = parseEvidence(draft.evidenceJson),
                    ),
                    // As the server's form: the best-ranked frame starts chosen.
                    selectedCandidate = candidates.firstOrNull()?.index,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: DataError.NotFound) {
                _state.value = DraftUiState.Expired
            } catch (error: Throwable) {
                _state.value = DraftUiState.Failed(error.userMessage())
            }
        }
    }

    /** The import's evidence, or null for a draft made from a written prompt. */
    private suspend fun parseEvidence(json: String): MediaEvidence? {
        if (json.trimUnicode().isEmpty()) return null
        return withContext(Dispatchers.Default) {
            runCatching { AppJson.decodeFromString<MediaEvidence>(json) }
                .getOrElse { throw AppError.Ai() }
        }
    }

    private fun idleReady(): DraftUiState.Ready? = (_state.value as? DraftUiState.Ready)?.takeIf { it.idle() }

    private suspend fun failWrite(error: Throwable) {
        if (draftIsGone()) {
            _state.value = DraftUiState.Expired
        } else {
            updateReady { it.copy(work = null, notice = error.userMessage()) }
        }
    }

    private suspend fun alterationFailed(message: String, needsSettings: Boolean) {
        if (draftIsGone()) {
            _state.value = DraftUiState.Expired
        } else {
            updateReady { it.copy(work = null, alterError = DraftAlterError(message, needsSettings)) }
        }
    }

    /** The draft can expire during a long alteration, as the server's alter_draft allows for. */
    private suspend fun draftIsGone(): Boolean {
        val error = runCatching { drafts.findDraft(draftId) }.exceptionOrNull()
        if (error is CancellationException) throw error
        return error is DataError.NotFound
    }

    private fun updateReady(transform: (DraftUiState.Ready) -> DraftUiState.Ready) {
        _state.update { current -> if (current is DraftUiState.Ready) transform(current) else current }
    }
}
