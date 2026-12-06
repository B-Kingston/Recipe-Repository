package com.reciperepository.app.ui.edit

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.data.repo.Block
import com.reciperepository.app.data.repo.BlockEdit
import com.reciperepository.app.data.repo.BlockMove
import com.reciperepository.app.data.repo.DataError
import com.reciperepository.app.data.repo.RecipeDetail
import com.reciperepository.app.data.repo.RecipeDetails
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.Step
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.GENERIC_FAILURE
import com.reciperepository.app.domain.Section
import com.reciperepository.app.domain.cleanPlateName
import com.reciperepository.app.domain.trimUnicode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the edit screen shows. */
sealed interface EditUiState {
    data object Loading : EditUiState
    data class Failed(val message: String) : EditUiState

    data class Content(
        val details: DetailsDraft,
        /** The details as stored, to tell whether the form has unsaved edits. */
        val baseline: DetailsDraft,
        val ingredients: List<Block>,
        val steps: List<Step>,
        val editor: BlockEditor? = null,
        val pendingDelete: DeleteTarget? = null,
        val busy: Boolean = false,
        val notice: EditNotice? = null,
        val confirmDiscard: Boolean = false,
        /** Set once the details are saved, so the screen returns to the recipe. */
        val savedDetails: Boolean = false,
    ) : EditUiState {
        val hasUnsavedChanges: Boolean
            get() = details != baseline || editor?.isDirty == true
    }
}

/** The details form's fields, kept as typed. */
data class DetailsDraft(
    val title: String,
    val plateName: String,
    val description: String,
    val servings: String,
    val prepMinutes: String,
    val cookMinutes: String,
)

/**
 * One block form. [saved] is the block's stored values (a blank block when adding)
 * and [draft] what the fields hold now.
 */
data class BlockEditor(val saved: BlockDraft, val draft: BlockDraft) {
    val isNew: Boolean get() = saved.id == null
    val isDirty: Boolean get() = draft != saved
}

data class BlockDraft(
    val id: String?,
    val section: Section,
    val text: String = "",
    val quantity: String = "",
    val unit: String = "",
    val optional: Boolean = false,
    val stepIngredients: String = "",
) {
    fun toEdit(): BlockEdit =
        BlockEdit(text, quantity, unit, optional, listOf(stepIngredients))
}

data class DeleteTarget(val id: String, val section: Section)

/** A refusal the screen words itself; [Error] carries the server's own message. */
sealed interface EditNotice {
    data object TitleRequired : EditNotice
    data object PlateNameInvalid : EditNotice
    data object NumbersInvalid : EditNotice
    data object BlockTextRequired : EditNotice
    data class Error(val text: String) : EditNotice
}

/**
 * Edits one recipe's details and blocks. Every write goes through [RecipeRepository],
 * which stamps the recipe, records a version and drops the AI chart on a block edit.
 * A save with nothing changed records nothing, as the server's forms do.
 */
class EditRecipeViewModel(
    private val recipeId: String,
    private val recipes: RecipeRepository,
) : ViewModel() {

    private val _state = MutableStateFlow<EditUiState>(EditUiState.Loading)
    val state: StateFlow<EditUiState> = _state.asStateFlow()

    init {
        load()
    }

    fun retry() {
        if (_state.value is EditUiState.Loading) return
        _state.value = EditUiState.Loading
        load()
    }

    fun updateDetails(details: DetailsDraft) = updateContent { it.copy(details = details) }

    fun saveDetails() {
        val content = contentOrNull() ?: return
        if (content.busy) return
        val details = content.details
        val title = details.title.trimUnicode()
        if (title.isEmpty()) return showNotice(EditNotice.TitleRequired)
        val plateName = cleanPlateName(details.plateName)
        if (plateName.isEmpty() && details.plateName.trimUnicode().isNotEmpty()) {
            return showNotice(EditNotice.PlateNameInvalid)
        }
        if (!numbersValid(details.servings, details.prepMinutes, details.cookMinutes)) {
            return showNotice(EditNotice.NumbersInvalid)
        }
        updateContent { it.copy(busy = true, notice = null) }
        launchWrite {
            recipes.updateRecipe(
                recipeId,
                RecipeDetails(
                    title = title,
                    description = details.description.trimUnicode(),
                    servings = number(details.servings),
                    prepMinutes = number(details.prepMinutes),
                    cookMinutes = number(details.cookMinutes),
                    plateName = plateName,
                ),
            )
            updateContent { it.copy(busy = false, savedDetails = true) }
        }
    }

    fun addBlock(section: Section) {
        val content = contentOrNull() ?: return
        if (content.busy || content.editor != null) return
        val blank = BlockDraft(id = null, section = section)
        updateContent { it.copy(editor = BlockEditor(saved = blank, draft = blank)) }
    }

    fun editBlock(id: String, section: Section) {
        val content = contentOrNull() ?: return
        if (content.busy || content.editor != null) return
        val saved = when (section) {
            Section.Ingredient -> content.ingredients.firstOrNull { it.id == id }?.toDraft()
            Section.Step -> content.steps.firstOrNull { it.id == id }?.toDraft()
        } ?: return
        updateContent { it.copy(editor = BlockEditor(saved = saved, draft = saved)) }
    }

    fun updateDraft(draft: BlockDraft) = updateContent { content ->
        content.editor?.let { content.copy(editor = it.copy(draft = draft)) } ?: content
    }

    fun cancelBlock() = updateContent { it.copy(editor = null) }

    fun saveBlock() {
        val content = contentOrNull() ?: return
        if (content.busy) return
        val editor = content.editor ?: return
        if (editor.draft.text.trimUnicode().isEmpty()) {
            return showNotice(EditNotice.BlockTextRequired)
        }
        updateContent { it.copy(busy = true, notice = null) }
        launchWrite {
            val id = editor.saved.id
            if (id == null) {
                recipes.addBlock(recipeId, editor.draft.section, editor.draft.toEdit())
            } else {
                recipes.updateBlock(recipeId, id, editor.draft.toEdit())
            }
            refresh(closeEditor = true)
        }
    }

    fun moveBlock(id: String, move: BlockMove) {
        val content = contentOrNull() ?: return
        if (content.busy) return
        updateContent { it.copy(busy = true, notice = null) }
        launchWrite {
            recipes.moveBlock(recipeId, id, move)
            refresh(closeEditor = false)
        }
    }

    fun requestDelete(id: String, section: Section) {
        if (contentOrNull()?.busy == true) return
        updateContent { it.copy(pendingDelete = DeleteTarget(id, section)) }
    }

    fun dismissDelete() = updateContent { it.copy(pendingDelete = null) }

    fun confirmDelete() {
        val content = contentOrNull() ?: return
        val target = content.pendingDelete ?: return
        if (content.busy) return
        updateContent { it.copy(busy = true, notice = null) }
        launchWrite {
            recipes.deleteBlock(recipeId, target.id)
            refresh(closeEditor = content.editor?.saved?.id == target.id, clearDelete = true)
        }
    }

    fun requestDiscard() = updateContent { it.copy(confirmDiscard = true) }

    fun dismissDiscard() = updateContent { it.copy(confirmDiscard = false) }

    fun noticeShown() = updateContent { it.copy(notice = null) }

    private fun load() {
        viewModelScope.launch {
            _state.value = try {
                val recipe = recipes.recipe(recipeId)
                EditUiState.Content(
                    details = recipe.toDraft(),
                    baseline = recipe.toDraft(),
                    ingredients = recipe.ingredients,
                    steps = recipe.steps,
                )
            } catch (error: Throwable) {
                EditUiState.Failed(error.displayMessage())
            }
        }
    }

    private suspend fun refresh(closeEditor: Boolean, clearDelete: Boolean = false) {
        val recipe = recipes.recipe(recipeId)
        updateContent {
            it.copy(
                ingredients = recipe.ingredients,
                steps = recipe.steps,
                editor = if (closeEditor) null else it.editor,
                pendingDelete = if (clearDelete) null else it.pendingDelete,
                busy = false,
            )
        }
    }

    private fun launchWrite(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                fail(error)
            }
        }
    }

    private fun fail(error: Throwable) {
        updateContent {
            it.copy(busy = false, notice = EditNotice.Error(error.displayMessage()))
        }
    }

    private fun showNotice(notice: EditNotice) {
        updateContent { it.copy(notice = notice) }
    }

    private fun updateContent(transform: (EditUiState.Content) -> EditUiState.Content) {
        _state.update { current ->
            if (current is EditUiState.Content) transform(current) else current
        }
    }

    private fun contentOrNull(): EditUiState.Content? = _state.value as? EditUiState.Content
}

private fun RecipeDetail.toDraft(): DetailsDraft = DetailsDraft(
    title = title,
    plateName = plateName,
    description = description,
    servings = servings?.toString().orEmpty(),
    prepMinutes = prepMinutes?.toString().orEmpty(),
    cookMinutes = cookMinutes?.toString().orEmpty(),
)

private fun Block.toDraft(): BlockDraft =
    BlockDraft(id, section, text, quantity, unit, optional)

private fun Step.toDraft(): BlockDraft = BlockDraft(
    id = id,
    section = Section.Step,
    text = text,
    stepIngredients = ingredients.joinToString("\n"),
)

/** An empty field is no number; anything else must parse. */
private fun number(raw: String): Long? = raw.trimUnicode().ifEmpty { null }?.toLongOrNull()

private fun numbersValid(vararg raws: String): Boolean = raws.all { raw ->
    val text = raw.trimUnicode()
    text.isEmpty() || text.toLongOrNull()?.let { it >= 0 } == true
}

private fun Throwable.displayMessage(): String = when (this) {
    is AppError -> userMessage
    is DataError -> message ?: GENERIC_FAILURE
    else -> GENERIC_FAILURE
}
