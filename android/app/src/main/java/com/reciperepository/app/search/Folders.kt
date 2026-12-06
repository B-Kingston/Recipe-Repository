package com.reciperepository.app.search

import com.reciperepository.app.data.repo.LibraryCard
import com.reciperepository.app.data.repo.fileAToZ

/** One folder of the library's fixed list. */
data class Folder(val slug: String, val name: String, val topic: String)

/**
 * The dish folders, in the order the library shows them. Their names and
 * topics come from src/folders.rs; the embedding examples that decided
 * automatic filing are gone with the sidecar, so recipes are filed by pin.
 */
val DISH_FOLDERS: List<Folder> = listOf(
    Folder("breakfast", "Breakfast", "Breakfast and brunch"),
    Folder("starters", "Snacks & starters", "Snacks and starters"),
    Folder("soups", "Soups & stews", "Soups and stews"),
    Folder("salads", "Salads", "Salads"),
    Folder("pasta", "Pasta & noodles", "Pasta and noodles"),
    Folder("rice", "Rice & grains", "Rice and grains"),
    Folder("chicken", "Chicken & poultry", "Chicken and poultry"),
    Folder("meat", "Beef, pork & lamb", "Beef, pork and lamb"),
    Folder("seafood", "Fish & seafood", "Fish and seafood"),
    Folder("vegetarian", "Vegetarian", "Vegetarian mains"),
    Folder("sides", "Sides", "Side dishes"),
    Folder("baking", "Breads & baking", "Breads and baking"),
    Folder("desserts", "Desserts & sweets", "Desserts and sweets"),
    Folder("drinks", "Drinks", "Drinks"),
    Folder("sauces", "Sauces & condiments", "Sauces and condiments"),
)

/** The cuisines, in the order the library shows them; Other comes last. */
val CUISINES: List<Folder> = listOf(
    Folder("italian", "Italian", "Italian"),
    Folder("french", "French", "French"),
    Folder("spanish", "Spanish", "Spanish"),
    Folder("greek", "Greek", "Greek"),
    Folder("middle-eastern", "Middle Eastern", "Middle Eastern"),
    Folder("indian", "Indian", "Indian"),
    Folder("thai", "Thai", "Thai"),
    Folder("vietnamese", "Vietnamese", "Vietnamese"),
    Folder("chinese", "Chinese", "Chinese"),
    Folder("japanese", "Japanese", "Japanese"),
    Folder("korean", "Korean", "Korean"),
    Folder("mexican", "Mexican", "Mexican"),
    Folder("american", "American", "American"),
    Folder("british", "British", "British"),
)

/** Recipes of no particular cuisine (or no clear one). */
val OTHER_CUISINE: Folder = Folder("other", "Other", "Other")

/** Recipes no folder or cuisine holds: no embeddings file them any more. */
val UNSORTED: Folder = Folder("unsorted", "Not sorted yet", "Not sorted yet")

private val CUISINE_FOLDERS: List<Folder> = CUISINES + OTHER_CUISINE

/** The library's saved view: the plain A–Z list, the dish folders, or the cuisines. */
enum class Shelf(val key: String, val label: String) {
    Az("az", "A–Z"),
    Folders("folders", "Folders"),
    Cuisines("cuisines", "Cuisines");

    /** The folders of this view, in the order the library shows them. */
    val folders: List<Folder>
        get() = when (this) {
            Az -> emptyList()
            Folders -> DISH_FOLDERS
            Cuisines -> CUISINE_FOLDERS
        }

    /** The folder of this view a recipe can be pinned in; Not sorted yet is not one. */
    fun pinnable(slug: String): Folder? = folders.firstOrNull { it.slug == slug }

    companion object {
        /** The saved view; an absent or unknown key files A to Z, as the server does. */
        fun fromKey(key: String?): Shelf = entries.firstOrNull { it.key == key } ?: Az
    }
}

/** One folder of one shelf: a search match or an open-folder link. */
data class FolderRef(val shelf: Shelf, val folder: Folder)

private val FOLDER_SHELVES = listOf(Shelf.Folders, Shelf.Cuisines)

/**
 * The folder an open-folder link names: a dish folder or a cuisine (Other
 * included), or Not sorted yet in the current view.
 */
fun resolve(slug: String, view: Shelf): FolderRef? {
    if (slug == UNSORTED.slug) {
        val shelf = if (view == Shelf.Cuisines) Shelf.Cuisines else Shelf.Folders
        return FolderRef(shelf, UNSORTED)
    }
    return FOLDER_SHELVES.firstNotNullOfOrNull { shelf ->
        shelf.folders.firstOrNull { it.slug == slug }?.let { FolderRef(shelf, it) }
    }
}

/** Words that end a folder search without changing it ("thai food"). */
private val QUERY_TAIL_WORDS: Set<String> =
    listOf("food", "cuisine", "recipe", "dish", "meal").map { tokens(it).single() }.toSet()

/**
 * The folder a search names outright: "thai", "Thai food", "dessert",
 * "soups and stews", "pork". Words are compared after [tokens] (lower case,
 * plurals folded); a folder answers to its name, its topic, and each part of
 * its name ("Beef, pork & lamb" answers "pork").
 */
fun matchQuery(query: String): FolderRef? {
    val words = tokens(query).toMutableList()
    while (words.size > 1 && words.last() in QUERY_TAIL_WORDS) words.removeAt(words.lastIndex)
    val wanted = words.joinToString(" ")
    if (wanted.isEmpty()) return null

    fun phrase(text: String) = tokens(text).joinToString(" ")

    return FOLDER_SHELVES.firstNotNullOfOrNull { shelf ->
        shelf.folders
            .filter { it.slug != OTHER_CUISINE.slug }
            .firstOrNull { folder ->
                phrase(folder.name) == wanted ||
                    phrase(folder.topic) == wanted ||
                    phrase(folder.slug.replace('-', ' ')) == wanted ||
                    folder.name.split('&', ',').any { phrase(it) == wanted }
            }
            ?.let { FolderRef(shelf, it) }
    }
}

/** The folder a recipe is filed in on [shelf]: its pin, else Not sorted yet. */
fun filedIn(shelf: Shelf, card: LibraryCard): String {
    val pin = when (shelf) {
        Shelf.Folders -> card.folder
        Shelf.Cuisines -> card.cuisine
        Shelf.Az -> return UNSORTED.slug
    }
    return shelf.pinnable(pin)?.slug ?: UNSORTED.slug
}

/** The top ticket of a folder stack lists this many dishes. */
const val STACK_TITLES: Int = 4

/** One folder of the Folders or Cuisines view: a stack of tickets on one pin. */
data class Stack(val folder: Folder, val count: Int, val titles: List<String>, val more: Int) {
    /** Papers showing under the top ticket: one per further recipe, up to two. */
    val layers: Int get() = (count - 1).coerceIn(0, 2)
}

/** The non-empty folders of a shelf, in the shelf's order with Not sorted yet last. */
fun stacks(shelf: Shelf, cards: List<LibraryCard>): List<Stack> {
    if (shelf == Shelf.Az) return emptyList()
    val filed = fileAToZ(cards)
    return (shelf.folders + UNSORTED).mapNotNull { folder ->
        val titles = filed.filter { filedIn(shelf, it) == folder.slug }.map { it.title }
        if (titles.isEmpty()) {
            null
        } else {
            Stack(
                folder = folder,
                count = titles.size,
                titles = titles.take(STACK_TITLES),
                more = (titles.size - STACK_TITLES).coerceAtLeast(0),
            )
        }
    }
}
