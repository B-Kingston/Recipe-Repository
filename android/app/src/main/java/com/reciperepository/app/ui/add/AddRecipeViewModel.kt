package com.reciperepository.app.ui.add

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.ai.flow.AiJobStatus
import com.reciperepository.app.ai.flow.GenerationJobs
import com.reciperepository.app.ai.flow.MAX_PROMPT_CHARS
import com.reciperepository.app.ai.flow.MediaCleaner
import com.reciperepository.app.data.repo.DataError
import com.reciperepository.app.data.repo.toAppError
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.GENERIC_FAILURE
import com.reciperepository.app.domain.PromptRoute
import com.reciperepository.app.domain.charCount
import com.reciperepository.app.domain.routePrompt
import com.reciperepository.app.media.importer.ImportOptions
import com.reciperepository.app.media.importer.VideoImporter
import com.reciperepository.app.ui.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/** Where the Add card goes once its work is under way. */
internal sealed interface AddDestination {
    data class Draft(val draftId: String) : AddDestination

    data class Import(val runId: String) : AddDestination
}

/**
 * What the card is busy with. Researching observes a generation job; importing is
 * only the moment before the import page opens.
 */
internal enum class AddWork { Idle, Researching, Importing }

/** A refusal the card shows in place. A service failure may point at Settings. */
internal sealed interface AddError {
    data class Service(val message: String, val needsSettings: Boolean) : AddError

    data class TooManyVideos(val count: Int) : AddError
}

internal data class AddUiState(
    val prompt: String = "",
    val route: PromptRoute = PromptRoute.Research,
    val links: List<DetectedLink> = emptyList(),
    val options: ImportOptions = ImportOptions(),
    val work: AddWork = AddWork.Idle,
    val error: AddError? = null,
    val destination: AddDestination? = null,
)

/**
 * The Add recipe card: one prompt that starts either a research generation, held by
 * [GenerationJobs], or a video import, held by [VideoImporter]. Both outlive the
 * screen; the job id kept in [savedState] lets the card resume watching one.
 */
internal class AddRecipeViewModel(
    sharedText: String?,
    private val jobs: GenerationJobs,
    private val cleaner: MediaCleaner,
    private val importer: VideoImporter,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    private val _state = MutableStateFlow(initialState(sharedText))
    val state: StateFlow<AddUiState> = _state.asStateFlow()

    init {
        savedState.get<String>(JOB_KEY)?.let { jobId ->
            _state.update { it.copy(work = AddWork.Researching) }
            launchWork { awaitJob(jobId) }
        }
    }

    fun setPrompt(text: String) {
        if (_state.value.work != AddWork.Idle) return
        val prompt = capPrompt(text)
        savedState[PROMPT_KEY] = prompt
        _state.update {
            it.copy(
                prompt = prompt,
                route = routePrompt(prompt),
                links = detectLinks(prompt),
                error = null,
            )
        }
    }

    fun removeLink(link: DetectedLink) = setPrompt(withoutLink(_state.value.prompt, link))

    fun setOptions(options: ImportOptions) {
        if (_state.value.work != AddWork.Idle) return
        savedState[OPTIONS_KEY] = AppJson.encodeToString(options)
        _state.update { it.copy(options = options, error = null) }
    }

    fun submit() {
        val current = _state.value
        if (current.work != AddWork.Idle || current.destination != null || current.prompt.isBlank()) return
        when (val route = routePrompt(current.prompt)) {
            PromptRoute.Research -> research(current.prompt)
            is PromptRoute.Video -> import(route)
            is PromptRoute.TooManyVideos -> fail(AddError.TooManyVideos(route.count))
        }
    }

    /** The card's destination has been handed to the navigation host. */
    fun destinationHandled() {
        _state.update { it.copy(destination = null) }
    }

    private fun research(prompt: String) {
        _state.update { it.copy(work = AddWork.Researching, error = null) }
        launchWork {
            val jobId = jobs.start(prompt)
            savedState[JOB_KEY] = jobId
            awaitJob(jobId)
        }
    }

    private suspend fun awaitJob(jobId: String) {
        // A missing row can never finish; a pending one is waited out.
        val job = jobs.observe(jobId).first { it == null || it.status != AiJobStatus.Pending }
        if (job == null) {
            savedState.remove<String>(JOB_KEY)
            fail(AddError.Service(GENERIC_FAILURE, needsSettings = false))
            return
        }
        when (job.status) {
            AiJobStatus.Done -> {
                val draftId = job.draftId
                savedState.remove<String>(JOB_KEY)
                if (draftId == null) {
                    fail(AddError.Service(GENERIC_FAILURE, needsSettings = false))
                } else {
                    _state.update { it.copy(work = AddWork.Idle, destination = AddDestination.Draft(draftId)) }
                }
            }

            AiJobStatus.Failed, AiJobStatus.NeedsSettings -> {
                savedState.remove<String>(JOB_KEY)
                fail(
                    AddError.Service(
                        message = job.error.ifEmpty { GENERIC_FAILURE },
                        needsSettings = job.status == AiJobStatus.NeedsSettings,
                    ),
                )
            }

            AiJobStatus.Pending -> Unit
        }
    }

    private fun import(video: PromptRoute.Video) {
        _state.update { it.copy(work = AddWork.Importing, error = null) }
        launchWork {
            // The server checks the cleaner before it stores a run; without one the
            // request would only fail later, on the import page.
            if (!cleaner.configured()) {
                fail(AddError.Service(AppError.MediaCleanerNotConfigured().userMessage, needsSettings = true))
                return@launchWork
            }
            val runId = importer.start(video.url, video.notes, _state.value.options)
            _state.update { it.copy(work = AddWork.Idle, destination = AddDestination.Import(runId)) }
        }
    }

    private fun launchWork(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                fail(AddError.Service(e.userMessage(), e.needsSettings()))
            }
        }
    }

    private fun fail(error: AddError) {
        _state.update {
            it.copy(work = AddWork.Idle, error = error)
        }
    }

    private fun initialState(sharedText: String?): AddUiState {
        val prompt = capPrompt(savedState.get<String>(PROMPT_KEY) ?: sharedText.orEmpty())
        val options = savedState.get<String>(OPTIONS_KEY)?.let { stored ->
            runCatching { AppJson.decodeFromString<ImportOptions>(stored) }.getOrNull()
        } ?: ImportOptions()
        return AddUiState(
            prompt = prompt,
            route = routePrompt(prompt),
            links = detectLinks(prompt),
            options = options,
        )
    }

    private companion object {
        const val PROMPT_KEY = "add_prompt"
        const val OPTIONS_KEY = "add_options"
        const val JOB_KEY = "add_job_id"
    }
}

/** The server's 4000-character textarea cap, counted as its `chars()` does. */
private fun capPrompt(text: String): String =
    if (text.charCount() <= MAX_PROMPT_CHARS) text
    else text.substring(0, text.offsetByCodePoints(0, MAX_PROMPT_CHARS))

private fun Throwable.needsSettings(): Boolean {
    val error = if (this is DataError) toAppError() else this
    return error is AppError.AiNotConfigured ||
        error is AppError.AiLoginRefused ||
        error is AppError.MediaCleanerNotConfigured
}
