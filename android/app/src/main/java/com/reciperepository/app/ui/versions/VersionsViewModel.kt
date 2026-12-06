package com.reciperepository.app.ui.versions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.data.repo.Note
import com.reciperepository.app.data.repo.NoteRepository
import com.reciperepository.app.data.repo.RecipeDetail
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.VersionDetail
import com.reciperepository.app.data.repo.VersionSummary
import com.reciperepository.app.data.repo.displayTimestamp
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.RecipeSnapshot
import com.reciperepository.app.ui.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The version history: the saved snapshots beside the live recipe, and
 * restoring or deleting one. The live recipe is the server's Current tab; a
 * stored version is read from its snapshot, not from the live tables.
 */
internal class VersionsViewModel(
    private val recipes: RecipeRepository,
    private val notes: NoteRepository,
    private val recipeId: String,
) : ViewModel() {

    private data class Controls(
        val selected: Long? = null,
        val restored: Boolean = false,
        val message: String? = null,
    )

    private sealed interface RecipeLoad {
        data class Ready(val detail: RecipeDetail) : RecipeLoad
        data class Failed(val message: String) : RecipeLoad
    }

    private sealed interface Detail {
        data object Current : Detail
        data object Loading : Detail
        data class Loaded(val detail: VersionDetail) : Detail
        data class Failed(val message: String) : Detail
    }

    private val controls = MutableStateFlow(Controls())
    private val retryTrigger = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val recipe: Flow<RecipeLoad> = retryTrigger.flatMapLatest {
        recipes.observeRecipe(recipeId)
            .map { detail ->
                if (detail == null) {
                    RecipeLoad.Failed(AppError.NotFound().userMessage)
                } else {
                    RecipeLoad.Ready(detail)
                }
            }
            .catch { emit(RecipeLoad.Failed(it.userMessage())) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val versions = retryTrigger.flatMapLatest { recipes.observeVersions(recipeId) }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val detail: Flow<Detail> = controls
        .map { it.selected }
        .distinctUntilChanged()
        .flatMapLatest { version ->
            if (version == null) {
                flowOf(Detail.Current)
            } else {
                flow<Detail> { emit(Detail.Loaded(recipes.findVersion(recipeId, version))) }
                    .onStart { emit(Detail.Loading) }
                    .catch { emit(Detail.Failed(it.userMessage())) }
            }
        }

    val state: StateFlow<VersionsUiState> = combine(
        combine(recipe, versions, notes.observeNotes(recipeId)) { load, summaries, cookNotes ->
            Triple(load, summaries, cookNotes)
        },
        controls,
        detail,
    ) { (load, summaries, cookNotes), control, selectedDetail ->
        when (load) {
            is RecipeLoad.Failed -> VersionsUiState.Failed(load.message)
            is RecipeLoad.Ready -> content(load.detail, summaries, cookNotes, control, selectedDetail)
        }
    }
        .catch { emit(VersionsUiState.Failed(it.userMessage())) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VersionsUiState.Loading)

    fun retry() = retryTrigger.update { it + 1 }

    fun selectVersion(version: Long?) = controls.update { it.copy(selected = version) }

    fun restore(version: Long) = launchAction {
        recipes.restoreVersion(recipeId, version)
        controls.update { it.copy(selected = null, restored = true) }
    }

    fun deleteVersion(version: Long) = launchAction {
        recipes.deleteVersion(recipeId, version)
        controls.update { it.copy(selected = null) }
    }

    fun dismissMessage() = controls.update { it.copy(message = null) }

    private fun launchAction(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                controls.update { it.copy(message = error.userMessage()) }
            }
        }
    }

    private fun content(
        recipeDetail: RecipeDetail,
        summaries: List<VersionSummary>,
        cookNotes: List<Note>,
        control: Controls,
        detail: Detail,
    ): VersionsUiState.Content {
        val tabs = summaries.map { VersionTabUi(it.version, it.label, it.createdDisplay) }
        val newest = summaries.firstOrNull()?.version
        val shown = when {
            control.selected == null -> currentSnapshot(recipeDetail)
            detail is Detail.Loaded -> savedSnapshot(detail.detail)
            else -> null
        }
        return VersionsUiState.Content(
            tabs = tabs,
            newestVersion = newest,
            selected = control.selected,
            shown = shown,
            detailError = (detail as? Detail.Failed)?.message,
            notes = control.selected
                ?.let { selected -> cookNotes.filter { it.version == selected } }
                .orEmpty()
                .map { VersionNoteUi(it.body, it.time) },
            restored = control.restored,
            message = control.message,
        )
    }

    private fun currentSnapshot(recipe: RecipeDetail): VersionSnapshotUi = VersionSnapshotUi(
        version = null,
        label = null,
        title = recipe.title,
        description = recipe.description,
        recorded = null,
        servings = recipe.servings,
        prepMinutes = recipe.prepMinutes,
        cookMinutes = recipe.cookMinutes,
        ingredients = recipe.ingredients.map {
            VersionIngredientUi(it.text, it.quantity, it.unit, it.optional)
        },
        steps = recipe.steps.mapIndexed { index, step ->
            VersionStepUi(index + 1, step.text, step.ingredients)
        },
    )

    private fun savedSnapshot(detail: VersionDetail): VersionSnapshotUi {
        val snapshot: RecipeSnapshot = detail.snapshot
        return VersionSnapshotUi(
            version = detail.version,
            label = detail.label,
            title = snapshot.title,
            description = snapshot.description,
            recorded = displayTimestamp(detail.createdAt),
            servings = snapshot.servings,
            prepMinutes = snapshot.prepMinutes,
            cookMinutes = snapshot.cookMinutes,
            ingredients = snapshot.ingredients.map {
                VersionIngredientUi(it.name, it.quantity, it.unit, it.optional)
            },
            steps = snapshot.steps.mapIndexed { index, step ->
                VersionStepUi(index + 1, step.text, step.ingredients)
            },
        )
    }
}
