package com.reciperepository.app.ui.recipe

import com.reciperepository.app.domain.ChartView
import com.reciperepository.app.domain.ServesLink
import com.reciperepository.app.domain.Source
import java.io.File

/** The two ways the recipe page reads: the card, or the cooking-flow chart. */
enum class RecipeView { Card, Chart }

/** One ingredient with its amount already scaled to the chosen servings. */
data class IngredientUi(
    val name: String,
    val quantity: String,
    val unit: String,
    val optional: Boolean,
)

/** One method step with its added ingredients scaled and its AI timer. */
data class StepUi(
    val number: Int,
    val text: String,
    val ingredients: List<String>,
    val timerSeconds: Long,
)

/** One pending dish-photo frame from a video import. */
data class ThumbnailUi(val index: Int, val seconds: Long, val photo: File)

/** The newest note, as the recipe page previews it. */
data class NoteUi(val body: String, val time: String, val fromChat: Boolean)

sealed interface RecipeUiState {
    data object Loading : RecipeUiState

    /** The recipe was deleted from this screen; the nav host leaves the page. */
    data object Deleted : RecipeUiState

    data class Failed(val message: String) : RecipeUiState

    data class Ready(
        val title: String,
        val description: String,
        val plateName: String,
        val photo: File?,
        val servings: Long?,
        val prepMinutes: Long?,
        val cookMinutes: Long?,
        val servingsLinks: List<ServesLink>,
        /** The recipe's written servings when the amounts shown are scaled from them. */
        val scaledFrom: Long?,
        val ingredients: List<IngredientUi>,
        val steps: List<StepUi>,
        val sources: List<Source>,
        val chart: ChartView,
        val view: RecipeView,
        val folder: String,
        val cuisine: String,
        val thumbnails: List<ThumbnailUi>,
        val latestNote: NoteUi?,
        /** A failed action, shown once in a snackbar. */
        val message: String? = null,
    ) : RecipeUiState
}
