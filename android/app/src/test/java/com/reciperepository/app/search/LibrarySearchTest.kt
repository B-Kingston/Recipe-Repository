package com.reciperepository.app.search

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.repo.fileAToZ
import com.reciperepository.app.domain.GeneratedRecipe
import com.reciperepository.app.domain.GeneratedStep
import com.reciperepository.app.domain.Ingredient
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibrarySearchTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var images: ImageStore
    private lateinit var recipes: RecipeRepository
    private lateinit var settings: SettingsRepository
    private lateinit var search: LibrarySearch

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        images = testImages(context)
        recipes = RecipeRepository(db, images)
        settings = SettingsRepository(db)
        search = LibrarySearch(recipes, settings)
    }

    @After
    fun tearDown() {
        db.close()
        clearImages(context)
    }

    @Test
    fun searchRanksWordsAndOpensNamedFolders(): Unit = runBlocking {
        val cookies = add(
            "Chocolate chip cookies",
            ingredients = listOf("butter", "chocolate"),
            steps = listOf("Bake until golden."),
        )
        val sumacRub = add("Sumac rub", ingredients = listOf("sumac"))
        val fattoush = add(
            "Fattoush",
            description = "A bread salad.",
            steps = listOf("Finish with a pinch of sumac."),
        )
        val chickenRice = add("Chicken and rice")
        val roastChicken = add("Roast chicken")
        val ricePudding = add("Rice pudding")
        val thaiGreen = add(
            "Thai green curry",
            description = "Fragrant.",
            ingredients = listOf("coconut milk"),
            steps = listOf("Simmer gently."),
        )
        val pad = add("Pad kra pao", ingredients = listOf("basil"), steps = listOf("Stir-fry the basil."))
        val thaiBasil = add("Thai basil chicken")
        add("Lemon tart", description = "A sharp lemon custard.")
        add("Focaccia", description = "Olive oil bread.")
        recipes.setRecipePin(thaiGreen, "", "thai")
        recipes.setRecipePin(pad, "", "thai")

        val found = result("cookies") as LibraryResult.Search
        assertEquals(listOf(cookies), found.recipes.map { it.id })
        assertEquals("cookies", found.query)

        assertEquals(listOf(cookies), (result("golden") as LibraryResult.Search).recipes.map { it.id })
        assertEquals(
            listOf(sumacRub, fattoush),
            (result("sumac") as LibraryResult.Search).recipes.map { it.id },
        )
        assertEquals(listOf(cookies), (result("  cookie \n") as LibraryResult.Search).recipes.map { it.id })

        assertEquals(LibraryResult.NoMatch("the and of"), result("the and of"))
        assertEquals(LibraryResult.NoMatch("saffron"), result("saffron"))

        val chicken = result("chicken rice") as LibraryResult.Search
        assertEquals(chickenRice, chicken.recipes.first().id)
        assertTrue(chicken.recipes.map { it.id }.containsAll(listOf(roastChicken, ricePudding)))

        val thai = result("thai food") as LibraryResult.Search
        assertEquals(Shelf.Cuisines, thai.folder?.shelf)
        assertEquals("thai", thai.folder?.folder?.slug)
        // The pinned Thai dishes come first A to Z, then the word matches outside them.
        assertEquals(listOf(pad, thaiGreen, thaiBasil), thai.recipes.map { it.id })

        val listing = result("") as LibraryResult.Listing
        assertEquals(Shelf.Az, listing.shelf)
        assertNull(listing.folder)
        assertEquals(11, listing.total)
        assertEquals("Chicken and rice", listing.recipes.first().title)
        assertEquals("Thai green curry", listing.recipes.last().title)
        assertTrue(listing.recipes.all { it.added.isNotEmpty() })
        assertEquals(listing.recipes, fileAToZ(listing.recipes))
    }

    @Test
    fun libraryViewsStackPinnedRecipesAndRememberTheChoice(): Unit = runBlocking {
        assertEquals(LibraryResult.EmptyLibrary, result(""))
        assertEquals(Shelf.Az, search.observeShelf().first())

        val cookies = add("Chocolate chip cookies")
        val tart = add("Lemon tart")
        val thaiGreen = add("Thai green curry")
        val pad = add("Pad kra pao")
        add("Focaccia")
        add("Dal")
        recipes.setRecipePin(cookies, "desserts", "american")
        recipes.setRecipePin(tart, "desserts", "french")
        recipes.setRecipePin(thaiGreen, "soups", "thai")
        recipes.setRecipePin(pad, "", "thai")

        search.setShelf(Shelf.Cuisines)
        assertEquals(Shelf.Cuisines, search.observeShelf().first())
        assertEquals("cuisines", settings.value("library_view"))
        val cuisines = result("") as LibraryResult.Stacks
        assertEquals(Shelf.Cuisines, cuisines.shelf)
        assertEquals(6, cuisines.total)
        assertEquals(
            listOf("french", "thai", "american", "unsorted"),
            cuisines.stacks.map { it.folder.slug },
        )
        assertEquals(listOf("Lemon tart"), cuisines.stacks[0].titles)
        assertEquals(listOf("Pad kra pao", "Thai green curry"), cuisines.stacks[1].titles)
        assertEquals(listOf("Chocolate chip cookies"), cuisines.stacks[2].titles)
        assertEquals(listOf("Dal", "Focaccia"), cuisines.stacks[3].titles)

        search.setShelf(Shelf.Folders)
        val folders = result("") as LibraryResult.Stacks
        assertEquals(listOf("soups", "desserts", "unsorted"), folders.stacks.map { it.folder.slug })
        assertEquals(listOf("Chocolate chip cookies", "Lemon tart"), folders.stacks[1].titles)
        assertEquals(folders.stacks, search.observeStacks(Shelf.Folders).first())
        assertTrue(search.observeStacks(Shelf.Az).first().isEmpty())

        val thai = requireNotNull(resolve("thai", Shelf.Folders))
        val inThai = search.folder(thai).first() as LibraryResult.Listing
        assertEquals(thai, inThai.folder)
        assertEquals(listOf(pad, thaiGreen), inThai.recipes.map { it.id })
        assertTrue(inThai.recipes.all { it.added.isNotEmpty() })
        val other = requireNotNull(resolve("other", Shelf.Folders))
        assertEquals(LibraryResult.EmptyFolder(other), search.folder(other).first())

        search.setShelf(Shelf.Az)
        assertEquals("az", settings.value("library_view"))
        assertEquals(Shelf.Az, search.observeShelf().first())
        val listing = result("") as LibraryResult.Listing
        assertEquals(6, listing.total)
        assertEquals("Chocolate chip cookies", listing.recipes.first().title)

        // The Group view is gone; the old saved value falls back to A to Z.
        settings.set("library_view", "group")
        assertEquals(Shelf.Az, search.observeShelf().first())
    }

    private suspend fun add(
        title: String,
        description: String = "",
        ingredients: List<String> = emptyList(),
        steps: List<String> = emptyList(),
    ): String = recipes.createRecipe(
        GeneratedRecipe(
            title = title,
            description = description,
            prepMinutes = 5,
            cookMinutes = 5,
            servings = 2,
            ingredients = ingredients.map { Ingredient(it, "1", "", false) },
            steps = steps.map { GeneratedStep(text = it) },
        ),
    )

    private suspend fun result(query: String): LibraryResult =
        search.results(flowOf(query)).first()
}
