package com.reciperepository.app.ui.versions

/** One version tab: the stored label and when it was recorded. */
data class VersionTabUi(val version: Long, val label: String, val recorded: String)

data class VersionIngredientUi(
    val name: String,
    val quantity: String,
    val unit: String,
    val optional: Boolean,
)

data class VersionStepUi(val number: Int, val text: String, val ingredients: List<String>)

/** One version's saved content, or the recipe as it is now on the Current tab. */
data class VersionSnapshotUi(
    /** The stored version number and label; null on the Current tab. */
    val version: Long?,
    val label: String?,
    val title: String,
    val description: String,
    val recorded: String?,
    val servings: Long?,
    val prepMinutes: Long?,
    val cookMinutes: Long?,
    val ingredients: List<VersionIngredientUi>,
    val steps: List<VersionStepUi>,
)

data class VersionNoteUi(val body: String, val time: String)

sealed interface VersionsUiState {
    data object Loading : VersionsUiState

    data class Failed(val message: String) : VersionsUiState

    data class Content(
        val tabs: List<VersionTabUi>,
        val newestVersion: Long?,
        /** null shows the Current tab. */
        val selected: Long?,
        /** null while the selected version is read. */
        val shown: VersionSnapshotUi?,
        val detailError: String? = null,
        val notes: List<VersionNoteUi> = emptyList(),
        /** Set once a restore has been saved; the nav host returns to the recipe. */
        val restored: Boolean = false,
        val message: String? = null,
    ) : VersionsUiState
}
