package com.reciperepository.app.ui.recipe

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.data.repo.DataError
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.Note
import com.reciperepository.app.data.repo.NoteRepository
import com.reciperepository.app.data.repo.RecipeDetail
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.ThumbnailCandidate
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.BlockLine
import com.reciperepository.app.domain.ChartRecipe
import com.reciperepository.app.domain.ChartStepInput
import com.reciperepository.app.domain.Scale
import com.reciperepository.app.domain.buildChart
import com.reciperepository.app.domain.inferStepIngredients
import com.reciperepository.app.domain.trimUnicode
import com.reciperepository.app.search.Shelf
import com.reciperepository.app.ui.transfer.writeExport
import com.reciperepository.app.ui.userMessage
import com.reciperepository.app.media.image.normalizedPhotoJpeg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import java.io.File

/**
 * The recipe page: the stored recipe, its dish photo candidates, and the
 * servings and view the server keeps in the query string (`?serves=`,
 * `?view=chart&step=`). Every action is a plain function; the screen observes
 * one immutable [state].
 */
internal class RecipeViewModel(
    private val recipes: RecipeRepository,
    private val notes: NoteRepository,
    private val images: ImageStore,
    private val resolver: ContentResolver,
    private val recipeId: String,
) : ViewModel() {

    private data class Controls(
        val servings: Long? = null,
        val view: RecipeView = RecipeView.Card,
        val step: Int? = null,
        val deleted: Boolean = false,
        val message: String? = null,
    )

    private sealed interface RecipeLoad {
        data class Ready(val detail: RecipeDetail) : RecipeLoad
        data class Failed(val message: String) : RecipeLoad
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

    val state: StateFlow<RecipeUiState> = combine(
        recipe,
        recipes.observeThumbnailCandidates(recipeId),
        notes.observeNotes(recipeId),
        controls,
    ) { load, candidates, cookNotes, control ->
        if (control.deleted) {
            RecipeUiState.Deleted
        } else {
            when (load) {
                is RecipeLoad.Failed -> RecipeUiState.Failed(load.message)
                is RecipeLoad.Ready -> ready(load.detail, candidates, cookNotes, control)
            }
        }
    }
        .flowOn(Dispatchers.Default)
        .catch { emit(RecipeUiState.Failed(it.userMessage())) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RecipeUiState.Loading)

    fun retry() = retryTrigger.update { it + 1 }

    fun selectServings(serves: Long) = controls.update { it.copy(servings = serves) }

    fun showCard() = controls.update { it.copy(view = RecipeView.Card, step = null) }

    fun showChart() = controls.update { it.copy(view = RecipeView.Chart, step = null) }

    /** "Start cooking" opens the chart focused on its first step. */
    fun startCooking() = controls.update { it.copy(view = RecipeView.Chart, step = 1) }

    fun focusStep(step: Int) = controls.update {
        it.copy(view = RecipeView.Chart, step = step)
    }

    /** Exit returns to the whole chart without a focused step. */
    fun exitStep() = controls.update { it.copy(step = null) }

    fun saveFiling(folder: String, cuisine: String) = launchAction {
        val folderSlug = folder.trimUnicode()
        val cuisineSlug = cuisine.trimUnicode()
        if (folderSlug.isNotEmpty() && Shelf.Folders.pinnable(folderSlug) == null) {
            throw DataError.Invalid("Unknown folder.")
        }
        if (cuisineSlug.isNotEmpty() && Shelf.Cuisines.pinnable(cuisineSlug) == null) {
            throw DataError.Invalid("Unknown cuisine.")
        }
        recipes.setRecipePin(recipeId, folderSlug, cuisineSlug)
    }

    fun chooseThumbnail(index: Int) = launchAction { recipes.chooseThumbnail(recipeId, index) }

    fun discardThumbnails() = launchAction { recipes.discardThumbnails(recipeId) }

    fun removeThumbnail() = launchAction { recipes.removeThumbnail(recipeId) }

    fun uploadPhoto(picked: Uri) = launchAction {
        recipes.uploadThumbnail(recipeId, normalizedPhotoJpeg(resolver, picked))
    }

    /** Uploads a photo the camera wrote to [file], then removes the temporary file. */
    fun uploadCameraPhoto(file: File) = launchAction {
        try {
            recipes.uploadThumbnail(recipeId, normalizedPhotoJpeg(file))
        } finally {
            file.delete()
        }
    }

    /** Writes this recipe, in the library export format, to the document at [uri]. */
    fun exportRecipe(uri: Uri) = launchAction { resolver.writeExport(recipes, uri, recipeId) }

    fun deleteRecipe() = launchAction {
        recipes.deleteRecipe(recipeId)
        controls.update { it.copy(deleted = true) }
    }

    fun showMessage(message: String) = controls.update { it.copy(message = message) }

    fun dismissMessage() = controls.update { it.copy(message = null) }

    /** A dish photo by its bare file name, for the hero shown while the recipe loads. */
    fun photo(name: String): File? = images.file(name)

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

    private fun ready(
        recipe: RecipeDetail,
        candidates: List<ThumbnailCandidate>,
        cookNotes: List<Note>,
        control: Controls,
    ): RecipeUiState.Ready {
        val scale = Scale.of(recipe.servings, control.servings, recipe.servingChoices)
        val blocks = recipe.ingredients.map {
            BlockLine(it.id, it.text, it.quantity, it.unit, it.optional)
        }
        val timers = stepTimers(recipe.chartJson, recipe.steps.size)
        val steps = recipe.steps.mapIndexed { index, step ->
            val shown = step.ingredients.ifEmpty { inferStepIngredients(step.text, blocks) }
            StepUi(
                number = index + 1,
                text = step.text,
                ingredients = shown.map(scale::line),
                timerSeconds = timers.getOrElse(index) { 0 },
            )
        }
        return RecipeUiState.Ready(
            title = recipe.title,
            description = recipe.description,
            plateName = recipe.plateName,
            photo = recipe.thumbnailPath?.let(images::file),
            servings = scale.serves,
            prepMinutes = recipe.prepMinutes,
            cookMinutes = recipe.cookMinutes,
            servingsLinks = scale.links(),
            scaledFrom = scale.original.takeIf { scale.isScaled() },
            ingredients = recipe.ingredients.map {
                IngredientUi(
                    name = it.text,
                    quantity = scale.quantity(it.quantity, it.unit),
                    unit = it.unit,
                    optional = it.optional,
                )
            },
            steps = steps,
            sources = recipe.sources,
            chart = buildChart(
                title = recipe.title,
                chartJson = recipe.chartJson,
                ingredients = blocks,
                steps = steps.map { ChartStepInput(it.text, it.ingredients) },
                requested = control.step,
                scale = scale,
            ),
            view = control.view,
            folder = recipe.folder,
            cuisine = recipe.cuisine,
            thumbnails = candidates.mapNotNull { candidate ->
                images.file(candidate.imagePath)?.let {
                    ThumbnailUi(candidate.index, candidate.seconds, it)
                }
            },
            latestNote = cookNotes.firstOrNull()?.let {
                NoteUi(body = it.body, time = it.time, fromChat = it.chatMessageId != null)
            },
            message = control.message,
        )
    }
}

/**
 * The card view's timers live in the AI chart beside their steps; a stored
 * chart for a different step list is ignored, as the chart itself ignores it.
 */
private fun stepTimers(chartJson: String, stepCount: Int): List<Long> =
    runCatching { AppJson.decodeFromString<ChartRecipe>(chartJson) }
        .getOrNull()
        ?.takeIf { it.version == 1 && it.steps.size == stepCount }
        ?.steps
        ?.map { it.timer_seconds }
        ?: List(stepCount) { 0L }
