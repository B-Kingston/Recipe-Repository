package com.reciperepository.app.ui.transfer

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.domain.TransferRead
import com.reciperepository.app.ui.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** How the last export or import ended. */
internal sealed interface TransferResult {
    data class Exported(val count: Int) : TransferResult

    data class Imported(val titles: List<String>) : TransferResult

    /** The file had problems; nothing was saved. */
    data class Rejected(val errors: List<String>) : TransferResult

    data class Failed(val message: String) : TransferResult
}

internal data class TransferUiState(
    val busy: Boolean = false,
    val result: TransferResult? = null,
)

/** The Library data screen: exporting the whole library and importing a JSON file. */
internal class TransferViewModel(
    private val recipes: RecipeRepository,
    private val resolver: ContentResolver,
) : ViewModel() {

    private val mutableState = MutableStateFlow(TransferUiState())
    val state: StateFlow<TransferUiState> = mutableState.asStateFlow()

    fun exportAll(uri: Uri) = launchTransfer {
        TransferResult.Exported(resolver.writeExport(recipes, uri))
    }

    fun importFrom(uri: Uri) = launchTransfer {
        when (val read = resolver.readImport(uri)) {
            is TransferRead.Recipes -> {
                recipes.importRecipes(read.recipes)
                TransferResult.Imported(read.recipes.map { it.title })
            }
            is TransferRead.Rejected -> TransferResult.Rejected(read.errors)
        }
    }

    private fun launchTransfer(work: suspend () -> TransferResult) {
        if (mutableState.value.busy) return
        mutableState.value = TransferUiState(busy = true)
        viewModelScope.launch {
            val result = try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                TransferResult.Failed(error.userMessage())
            }
            mutableState.value = TransferUiState(result = result)
        }
    }
}
