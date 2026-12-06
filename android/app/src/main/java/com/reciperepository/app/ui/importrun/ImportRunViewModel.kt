package com.reciperepository.app.ui.importrun

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.media.importer.ImportRun
import com.reciperepository.app.media.importer.ImportStatus
import com.reciperepository.app.media.importer.VideoImporter
import com.reciperepository.app.ui.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the import page shows: the run, the first frame, or an expired or failed read. */
internal sealed interface ImportRunUiState {
    data object Loading : ImportRunUiState

    /** The run was pruned or never existed; the server answers 404 for the same page. */
    data class Unavailable(val message: String) : ImportRunUiState

    data class Content(val run: ImportRun, val notice: String? = null) : ImportRunUiState
}

/**
 * One video import as its page sees it. Every stage is run by [VideoImporter]'s
 * worker and recorded in Room, so leaving and returning finds the same picture.
 */
internal class ImportRunViewModel(
    private val runId: String,
    private val importer: VideoImporter,
) : ViewModel() {

    private val _state = MutableStateFlow<ImportRunUiState>(ImportRunUiState.Loading)
    val state: StateFlow<ImportRunUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                importer.observe(runId).collect { run ->
                    _state.update { current ->
                        if (run == null) {
                            ImportRunUiState.Unavailable(AppError.NotFound().userMessage)
                        } else {
                            ImportRunUiState.Content(run, (current as? ImportRunUiState.Content)?.notice)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.value = ImportRunUiState.Unavailable(e.userMessage())
            }
        }
    }

    fun retry() {
        val run = (_state.value as? ImportRunUiState.Content)?.run ?: return
        if (run.status != ImportStatus.Failed) return
        viewModelScope.launch {
            try {
                importer.retry(runId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { current ->
                    if (current is ImportRunUiState.Content) {
                        current.copy(notice = e.userMessage())
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun noticeShown() = _state.update {
        if (it is ImportRunUiState.Content) it.copy(notice = null) else it
    }
}
