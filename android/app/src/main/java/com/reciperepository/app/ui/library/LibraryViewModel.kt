package com.reciperepository.app.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.LibraryCard
import com.reciperepository.app.domain.charCount
import com.reciperepository.app.search.FolderRef
import com.reciperepository.app.search.LibraryResult
import com.reciperepository.app.search.LibrarySearch
import com.reciperepository.app.search.QUERY_LIMIT
import com.reciperepository.app.search.Shelf
import com.reciperepository.app.ui.userMessage
import com.reciperepository.app.work.ActiveItem
import com.reciperepository.app.work.ActiveWork
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/** What the library body shows: the page, the wait, or a failure the cook can retry. */
sealed interface LibraryContent {
    data object Loading : LibraryContent

    data class Failed(val message: String) : LibraryContent

    data class Ready(val result: LibraryResult) : LibraryContent
}

/** The library page: the live query, the saved shelf, and whichever page they select. */
data class LibraryUiState(
    val shelf: Shelf = Shelf.Az,
    /** What the cook typed, before the search debounce. */
    val query: String = "",
    val content: LibraryContent = LibraryContent.Loading,
    /** Running and unopened background work shown above the list. */
    val active: List<ActiveItem> = emptyList(),
)

/** Whether the page shows one opened folder rather than a shelf or a search. */
val LibraryUiState.inFolder: Boolean
    get() {
        val result = (content as? LibraryContent.Ready)?.result ?: return false
        return result is LibraryResult.EmptyFolder || (result is LibraryResult.Listing && result.folder != null)
    }

/**
 * The library screen's state. Ports the server's live search (`home`) with its
 * saved A–Z / Folders / Cuisines view and folder stacks.
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class LibraryViewModel(
    private val search: LibrarySearch,
    private val images: ImageStore,
    private val activeWork: ActiveWork,
) : ViewModel() {

    private val typed = MutableStateFlow("")
    private val openedFolder = MutableStateFlow<FolderRef?>(null)

    /** Bumped by [retry] so the Room flows below are subscribed afresh. */
    private val refresh = MutableStateFlow(0)

    private val browse: Flow<LibraryContent> = refresh.flatMapLatest {
        search.results(typed.debounce(SEARCH_DEBOUNCE_MS).distinctUntilChanged())
            .map<LibraryResult, LibraryContent> { LibraryContent.Ready(it) }
            .catch { emit(failed(it)) }
    }

    private val folderPage: Flow<LibraryContent?> =
        combine(refresh, openedFolder) { _, folder -> folder }
            .flatMapLatest { folder ->
                if (folder == null) {
                    flowOf<LibraryContent?>(null)
                } else {
                    search.folder(folder)
                        .map<LibraryResult, LibraryContent> { LibraryContent.Ready(it) }
                        .catch { emit(failed(it)) }
                }
            }

    val state: StateFlow<LibraryUiState> =
        combine(
            combine(typed, search.observeShelf(), browse, openedFolder, folderPage) {
                query, shelf, page, folder, folderResult ->
                LibraryUiState(
                    shelf = shelf,
                    query = query,
                    content = if (folder == null) page else folderResult ?: LibraryContent.Loading,
                )
            },
            activeWork.observe().catch { emit(emptyList()) },
        ) { page, active -> page.copy(active = active) }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = LibraryUiState(),
        )

    fun setQuery(raw: String) {
        typed.value = capQuery(raw)
        if (raw.isNotBlank()) openedFolder.value = null
    }

    fun clearQuery() {
        typed.value = ""
    }

    fun setShelf(shelf: Shelf) {
        openedFolder.value = null
        viewModelScope.launch { search.setShelf(shelf) }
    }

    /** Opens a folder listing, filing the library under that shelf from now on. */
    fun openFolder(folder: FolderRef) {
        typed.value = ""
        openedFolder.value = folder
        viewModelScope.launch { search.setShelf(folder.shelf) }
    }

    fun closeFolder() {
        openedFolder.value = null
    }

    fun retry() {
        refresh.value += 1
    }

    /** Opening or dismissing finished work settles it and drops its notification. */
    fun settle(item: ActiveItem) {
        viewModelScope.launch { activeWork.markSeen(item) }
    }

    /** The dish photo on a ticket, resolved from the bare file name Room stores. */
    fun photo(card: LibraryCard): File? = card.thumbnailPath?.let(images::file)

    private fun failed(error: Throwable): LibraryContent =
        LibraryContent.Failed(error.userMessage())
}

/** The server debounces its live search 350 ms; on a phone 250 ms still feels immediate. */
private const val SEARCH_DEBOUNCE_MS = 250L

/** The server's 200-character cap, counted in characters as its normalizer does. */
private fun capQuery(raw: String): String =
    if (raw.charCount() <= QUERY_LIMIT) raw
    else raw.substring(0, raw.offsetByCodePoints(0, QUERY_LIMIT))
