package com.reciperepository.app.search

import com.reciperepository.app.data.libraryCard
import com.reciperepository.app.data.repo.LibraryCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FoldersTest {

    /** match_query, resolve, pins and stacks as src/tests/folders.rs pins them down. */
    @Test
    fun folderQueriesResolveAndStackLikeTheServer() {
        fun found(query: String) = matchQuery(query)?.let { it.shelf to it.folder.slug }

        assertEquals(Shelf.Cuisines to "thai", found("thai"))
        assertEquals(Shelf.Cuisines to "thai", found("  Thai food "))
        assertEquals(Shelf.Cuisines to "middle-eastern", found("middle eastern cuisine"))
        assertEquals(Shelf.Folders to "desserts", found("dessert"))
        assertEquals(Shelf.Folders to "soups", found("Soups and stews"))
        assertEquals(Shelf.Folders to "soups", found("soup"))
        assertEquals(Shelf.Folders to "meat", found("pork"))
        assertEquals(Shelf.Folders to "pasta", found("noodles"))
        assertEquals(Shelf.Folders to "sides", found("side dish"))
        assertEquals(Shelf.Folders to "baking", found("breads"))
        assertEquals(Shelf.Folders to "breakfast", found("breakfast and brunch"))
        assertEquals(Shelf.Folders to "vegetarian", found("vegetarian mains"))
        assertNull(found("chicken soup"))
        assertNull(found("other"))
        assertNull(found("food"))
        assertNull(found("brunch"))
        assertNull(found("the and"))

        fun resolved(slug: String, view: Shelf) =
            resolve(slug, view)?.let { it.shelf to it.folder.slug }

        assertEquals(Shelf.Cuisines to "thai", resolved("thai", Shelf.Folders))
        assertEquals(Shelf.Cuisines to "other", resolved("other", Shelf.Folders))
        assertEquals(Shelf.Folders to "desserts", resolved("desserts", Shelf.Cuisines))
        assertEquals(Shelf.Cuisines to "unsorted", resolved("unsorted", Shelf.Cuisines))
        assertEquals(Shelf.Folders to "unsorted", resolved("unsorted", Shelf.Az))
        assertNull(resolved("nowhere", Shelf.Az))

        assertEquals("desserts", Shelf.Folders.pinnable("desserts")?.slug)
        assertEquals("other", Shelf.Cuisines.pinnable("other")?.slug)
        assertNull(Shelf.Folders.pinnable("thai"))
        assertNull(Shelf.Folders.pinnable("other"))
        assertNull(Shelf.Cuisines.pinnable("unsorted"))
        assertNull(Shelf.Az.pinnable("desserts"))

        val cards = ArrayList<LibraryCard>()
        cards += libraryCard("Unfiled")
        for (title in listOf("Pavlova", "brownies", "Apple pie", "Eton mess", "Custard", "2-minute mug cake")) {
            cards += libraryCard(title).copy(folder = "desserts")
        }
        cards += libraryCard("Shakshuka").copy(folder = "breakfast")

        val byFolder = stacks(Shelf.Folders, cards)
        assertEquals(listOf("breakfast", "desserts", "unsorted"), byFolder.map { it.folder.slug })
        val desserts = byFolder[1]
        assertEquals(6, desserts.count)
        assertEquals(listOf("2-minute mug cake", "Apple pie", "brownies", "Custard"), desserts.titles)
        assertEquals(2, desserts.more)
        assertEquals(2, desserts.layers)
        assertEquals(0, byFolder[0].layers)

        val cuisineCards = listOf(
            libraryCard("Green curry").copy(cuisine = "thai"),
            libraryCard("Pad kra pao").copy(cuisine = "thai"),
            libraryCard("Croissant").copy(cuisine = "french"),
            libraryCard("Toastie").copy(cuisine = "other"),
            libraryCard("Focaccia"),
        )
        assertEquals(
            listOf("french", "thai", "other", "unsorted"),
            stacks(Shelf.Cuisines, cuisineCards).map { it.folder.slug },
        )
        assertEquals(
            "other",
            filedIn(Shelf.Cuisines, libraryCard("Toastie").copy(cuisine = "other")),
        )
        assertEquals(
            "unsorted",
            filedIn(Shelf.Folders, libraryCard("Thai curry").copy(folder = "thai")),
        )
        assertEquals(
            "thai",
            filedIn(Shelf.Cuisines, libraryCard("Green curry").copy(cuisine = "thai")),
        )
    }
}
