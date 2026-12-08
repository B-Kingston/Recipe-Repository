package com.reciperepository.app.search

import com.reciperepository.app.data.repo.LibraryCard
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.RecipeSource
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.repo.fileAToZ
import com.reciperepository.app.data.repo.stampAdded
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn

/** What the library shows below its search field. */
sealed interface LibraryResult {
    /** A board of tickets: the A–Z library, or one open folder. */
    data class Listing(
        val shelf: Shelf,
        /** The open folder, or null for the A–Z library. */
        val folder: FolderRef?,
        val recipes: List<LibraryCard>,
        /** Every recipe in the library, whatever the page shows. */
        val total: Int,
    ) : LibraryResult

    /** The Folders or Cuisines view: one stack per non-empty folder. */
    data class Stacks(val shelf: Shelf, val stacks: List<Stack>, val total: Int) : LibraryResult

    /** Ranked results for [query]; the recipes of [folder] come first, A to Z. */
    data class Search(
        val query: String,
        /** The folder the query names, or null when it names none. */
        val folder: FolderRef?,
        val recipes: List<LibraryCard>,
    ) : LibraryResult

    /** The server's "No recipes yet." state. */
    data object EmptyLibrary : LibraryResult

    /** The server's "Nothing in this folder." state. */
    data class EmptyFolder(val folder: FolderRef) : LibraryResult

    /** The server's "No dishes match." state. */
    data class NoMatch(val query: String) : LibraryResult
}

/**
 * The library page: search, the saved A–Z / Folders / Cuisines view and its
 * folder stacks. Ports src/recipes.rs `home` and src/folders.rs without
 * groups, embeddings or an open-folder URL parameter.
 */
class LibrarySearch(
    recipes: RecipeRepository,
    private val settings: SettingsRepository,
    /** Holds the one shared index while anything observes it. */
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    /**
     * Built off the main thread once per library change and shared by every
     * page. A failure is carried as a value so each observer sees it; the
     * observers then stop, which drops the failure and lets a retry rebuild.
     */
    private val index: Flow<LibraryIndex> = recipes.observeSearchSources()
        .map { sources ->
            Result.success(
                LibraryIndex(
                    sources = sources,
                    documents = sources.map {
                        KeywordDocument(
                            id = it.card.id,
                            terms = keywordTerms(it.card.title, it.card.description, it.blocks),
                        )
                    },
                ),
            )
        }
        .catch { emit(Result.failure(it)) }
        .flowOn(Dispatchers.Default)
        .shareIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)
        .map { it.getOrThrow() }

    /** The saved library view; an absent or unknown value files A to Z. */
    fun observeShelf(): Flow<Shelf> =
        settings.observe(KEY_LIBRARY_VIEW).map(Shelf::fromKey).distinctUntilChanged()

    suspend fun setShelf(shelf: Shelf) {
        settings.set(KEY_LIBRARY_VIEW, shelf.key)
    }

    /**
     * The page state for [query], updated as the library or the saved view
     * changes. A blank query browses; the search field debounces its own input.
     */
    fun results(query: Flow<String>): Flow<LibraryResult> =
        combine(query, observeShelf(), index) { raw, shelf, index ->
            evaluate(raw, shelf, index)
        }.flowOn(Dispatchers.Default)

    /** The folder stacks of the Folders or Cuisines view. */
    fun observeStacks(shelf: Shelf): Flow<List<Stack>> =
        index.map { stacks(shelf, it.sources.map(RecipeSource::card)) }.flowOn(Dispatchers.Default)

    /** The tickets of one open folder, A to Z, or "Nothing in this folder." */
    fun folder(ref: FolderRef): Flow<LibraryResult> = index.map {
        val cards = it.sources.map(RecipeSource::card)
        val members = fileAToZ(cards.filter { card -> filedIn(ref.shelf, card) == ref.folder.slug })
        if (members.isEmpty()) {
            LibraryResult.EmptyFolder(ref)
        } else {
            LibraryResult.Listing(ref.shelf, ref, stampAdded(members), cards.size)
        }
    }.flowOn(Dispatchers.Default)

    private fun evaluate(raw: String, shelf: Shelf, index: LibraryIndex): LibraryResult {
        val query = normalizeQuery(raw)
        return if (query.isEmpty()) browse(shelf, index.sources) else search(query, index)
    }

    private fun browse(shelf: Shelf, sources: List<RecipeSource>): LibraryResult {
        val cards = sources.map(RecipeSource::card)
        if (cards.isEmpty()) return LibraryResult.EmptyLibrary
        return if (shelf == Shelf.Az) {
            LibraryResult.Listing(shelf, null, stampAdded(fileAToZ(cards)), cards.size)
        } else {
            LibraryResult.Stacks(shelf, stacks(shelf, cards), cards.size)
        }
    }

    private fun search(query: String, index: LibraryIndex): LibraryResult {
        val remaining = index.sources.associateBy { it.card.id }.toMutableMap()
        val found = ArrayList<LibraryCard>()
        val matched = matchQuery(query)
        if (matched != null) {
            val members = index.sources.map(RecipeSource::card)
                .filter { filedIn(matched.shelf, it) == matched.folder.slug }
            for (card in fileAToZ(members)) {
                remaining.remove(card.id)?.let { found += card }
            }
        }
        for (id in keywordRank(query, index.documents)) {
            remaining.remove(id)?.let { found += it.card }
        }
        return if (found.isEmpty()) {
            LibraryResult.NoMatch(query)
        } else {
            LibraryResult.Search(query, matched, stampAdded(found))
        }
    }

    private companion object {
        /** The server's app_settings key for the library view. */
        const val KEY_LIBRARY_VIEW = "library_view"
    }
}

/** The library and every recipe's search terms, built once per library change. */
private class LibraryIndex(val sources: List<RecipeSource>, val documents: List<KeywordDocument>)
