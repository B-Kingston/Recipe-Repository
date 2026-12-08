package com.reciperepository.app.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.fakeJpeg
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.ChangeState
import com.reciperepository.app.data.db.ChatMessageEntity
import com.reciperepository.app.data.db.ChatRole
import com.reciperepository.app.data.db.ChatStatus
import com.reciperepository.app.domain.ChartRecipe
import com.reciperepository.app.domain.Section
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.TransferRead
import com.reciperepository.app.domain.TransferSource
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.encodeTransfer
import com.reciperepository.app.domain.readTransfer
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.OffsetDateTime
import java.util.Base64
import kotlin.random.Random

@OptIn(ExperimentalKotest::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecipeRepositoryTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var images: ImageStore
    private lateinit var recipes: RecipeRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        images = testImages(context)
        recipes = RecipeRepository(db, images)
    }

    @After
    fun tearDown() {
        db.close()
        clearImages(context)
    }

    @Test
    fun recipe_lifecycle_edits_versions_and_chart_together(): Unit = runBlocking {
        val id = recipes.createRecipe(
            recipe = generatedRecipe(),
            sources = listOf(Source("Reel", "https://www.instagram.com/reel/AbCdEf123/")),
            chart = ChartRecipe.fromGenerated(generatedRecipe()),
        )
        assertEquals("Shakshuka", recipes.observeRecipe(id).first()?.title)
        assertEquals(1, recipes.observeVersions(id).first().size)
        var detail = recipes.recipe(id)
        assertEquals("Shakshuka", detail.title)
        assertEquals(listOf("eggs", "tomatoes", "olive oil"), detail.ingredients.map { it.text })
        assertEquals(listOf("2 tbsp olive oil", "800 g tomatoes", "6 eggs"), detail.steps.map { it.ingredients.single() })
        assertEquals("https://www.instagram.com/reel/AbCdEf123/", detail.sources.single().url)
        assertTrue(detail.chartJson.isNotEmpty())
        assertEquals(listOf("Recipe created with AI"), recipes.versions(id).map { it.label })
        assertEquals(recipes.recipeSnapshot(id), recipes.findVersion(id, 1).snapshot)

        val card = recipes.observeLibrary().first().single()
        assertEquals("35 min", card.totalTime)
        assertEquals("Serves 4", card.serves)
        assertEquals("S", plateInitial(card.title))
        assertEquals(3, card.ingredients.size)
        assertTrue(card.added.isNotEmpty())

        val firstStamp = detail.updatedAt
        assertTrue(
            recipes.updateRecipe(
                id,
                RecipeDetails(
                    title = "Green shakshuka",
                    description = "Spicy.",
                    servings = 6,
                    prepMinutes = 15,
                    cookMinutes = 30,
                    plateName = "Shakshuka",
                ),
            ),
        )
        detail = recipes.recipe(id)
        assertNotEquals(firstStamp, detail.updatedAt)
        assertEquals("Green shakshuka", detail.title)
        assertEquals(listOf("Details edited", "Recipe created with AI"), recipes.versions(id).map { it.label })
        assertEquals("Green shakshuka", recipes.findVersion(id, 2).snapshot.title)

        val noOpStamp = detail.updatedAt
        assertFalse(
            recipes.updateRecipe(
                id,
                RecipeDetails("Green shakshuka", "Spicy.", 6, 15, 30, "Shakshuka"),
            ),
        )
        assertEquals(noOpStamp, recipes.recipe(id).updatedAt)
        assertEquals(2, recipes.versions(id).size)

        val salt = recipes.addBlock(id, Section.Ingredient, BlockEdit("salt", "1", "tsp"))
        detail = recipes.recipe(id)
        assertEquals("", detail.chartJson)
        assertEquals("Ingredient added", recipes.versions(id).first().label)

        val editedStamp = detail.updatedAt
        assertFalse(recipes.updateBlock(id, salt, BlockEdit("salt", "1", "tsp")))
        assertEquals(editedStamp, recipes.recipe(id).updatedAt)
        assertTrue(recipes.updateBlock(id, salt, BlockEdit("sea salt", "1", "tsp")))
        assertEquals("Ingredient edited", recipes.versions(id).first().label)

        val serve = recipes.addBlock(
            id,
            Section.Step,
            BlockEdit("Serve.", stepIngredients = listOf("1 tsp sea salt")),
        )
        val eat = recipes.addBlock(id, Section.Step, BlockEdit("Eat."))
        assertEquals(listOf("1 tsp sea salt"), recipes.recipe(id).steps.single { it.id == serve }.ingredients)

        assertTrue(recipes.moveBlock(id, serve, BlockMove.Down))
        detail = recipes.recipe(id)
        assertTrue(detail.steps.single { it.id == eat }.position < detail.steps.single { it.id == serve }.position)
        assertEquals("Step reordered", recipes.versions(id).first().label)
        assertContiguous(detail.ingredients, detail.steps)

        val beforeDelete = recipes.recipe(id).updatedAt
        recipes.deleteBlock(id, eat)
        detail = recipes.recipe(id)
        assertNotEquals(beforeDelete, detail.updatedAt)
        assertEquals("Step deleted", recipes.versions(id).first().label)
        assertContiguous(detail.ingredients, detail.steps)
        assertEquals(recipes.recipeSnapshot(id), recipes.findVersion(id, recipes.versions(id).first().version).snapshot)

        val newest = recipes.versions(id).first().version
        assertTrue(
            runCatching { recipes.deleteVersion(id, newest) }.exceptionOrNull() is DataError.Invalid,
        )
        recipes.deleteVersion(id, 2)
        assertTrue(
            runCatching { recipes.findVersion(id, 2) }.exceptionOrNull() is DataError.NotFound,
        )

        assertTrue(recipes.restoreVersion(id, 1))
        detail = recipes.recipe(id)
        assertEquals("Shakshuka", detail.title)
        assertEquals("Shakshuka", detail.plateName)
        assertEquals("", detail.chartJson)
        assertEquals("Restored version 1", recipes.versions(id).first().label)
        assertEquals(listOf("2 tbsp olive oil"), detail.steps.first().ingredients)
        assertEquals(recipes.recipeSnapshot(id), recipes.findVersion(id, recipes.versions(id).first().version).snapshot)
        assertFalse(recipes.restoreVersion(id, 1))
    }

    @Test
    fun dish_photos_and_recipe_deletion_remove_their_files(): Unit = runBlocking {
        val id = recipes.createRecipe(generatedRecipe())
        val untouched = recipes.recipe(id).updatedAt
        recipes.storeThumbnailCandidates(
            id,
            listOf(ThumbCandidate(3, fakeJpeg(1)), ThumbCandidate(7, fakeJpeg(2))),
        )
        val candidates = recipes.thumbnailCandidates(id)
        assertEquals(listOf(0, 1), candidates.map { it.index })
        assertEquals(listOf(3L, 7L), candidates.map { it.seconds })
        assertTrue(requireNotNull(images.file(candidates[0].imagePath)).exists())

        recipes.chooseThumbnail(id, 1)
        val chosen = requireNotNull(recipes.recipe(id).thumbnailPath)
        assertEquals(candidates[1].imagePath, chosen)
        assertFalse(requireNotNull(images.file(candidates[0].imagePath)).exists())
        assertTrue(requireNotNull(images.file(chosen)).exists())
        assertEquals(untouched, recipes.recipe(id).updatedAt)
        assertEquals(1, recipes.versions(id).size)

        recipes.uploadThumbnail(id, fakeJpeg(3))
        assertFalse(requireNotNull(images.file(chosen)).exists())
        val uploaded = requireNotNull(recipes.recipe(id).thumbnailPath)
        assertTrue(requireNotNull(images.file(uploaded)).exists())
        assertEquals(untouched, recipes.recipe(id).updatedAt)

        recipes.storeThumbnailCandidates(id, listOf(ThumbCandidate(1, fakeJpeg(4))))
        val pending = recipes.thumbnailCandidates(id).single()
        recipes.removeThumbnail(id)
        assertNull(recipes.recipe(id).thumbnailPath)
        assertFalse(requireNotNull(images.file(uploaded)).exists())
        assertFalse(requireNotNull(images.file(pending.imagePath)).exists())

        recipes.uploadThumbnail(id, fakeJpeg(5))
        val deletedThumb = requireNotNull(recipes.recipe(id).thumbnailPath)
        recipes.storeThumbnailCandidates(id, listOf(ThumbCandidate(2, fakeJpeg(6))))
        val deletedCandidate = recipes.thumbnailCandidates(id).single().imagePath
        val notes = NoteRepository(db, images)
        notes.insertNote(id, null, "Family loved it", photo = fakeJpeg(7))
        val notePhoto = requireNotNull(notes.notes(id).single().photoPath)

        recipes.deleteRecipe(id)
        for (file in listOf(deletedThumb, deletedCandidate, notePhoto)) {
            assertFalse(requireNotNull(images.file(file)).exists())
        }
        assertTrue(runCatching { recipes.recipe(id) }.exceptionOrNull() is DataError.NotFound)
        assertTrue(db.blockDao().blocks(id).isEmpty())
        assertTrue(recipes.versions(id).isEmpty())
        assertTrue(notes.notes(id).isEmpty())
        assertNull(images.file("/etc/passwd"))
    }

    @Test
    fun export_then_import_into_an_empty_library_keeps_the_wire_form(): Unit = runBlocking {
        recipes.createRecipe(
            generatedRecipe(title = "Apple pie", plateName = "Pie"),
            sources = listOf(Source("Reel", "https://a.example"), Source("Blog", "https://b.example")),
        )
        val shakshuka = recipes.createRecipe(generatedRecipe())
        recipes.setRecipePin(shakshuka, "breakfast", "other")

        val exported = recipes.exportRecipes()

        assertEquals(listOf("Apple pie", "Shakshuka"), exported.map { it.title })
        val exportedShakshuka = exported.last()
        assertEquals(listOf(exportedShakshuka), recipes.exportRecipes(shakshuka))
        assertEquals(listOf("eggs", "tomatoes", "olive oil"), exportedShakshuka.ingredients.map { it.name })
        assertEquals(
            listOf("2 tbsp olive oil", "800 g tomatoes", "6 eggs"),
            exportedShakshuka.steps.map { it.ingredients.single() },
        )
        assertEquals("breakfast", exportedShakshuka.folder)
        assertEquals(listOf("https://a.example", "https://b.example"), exported.first().sources.map { it.url })

        val emptyDb = testDatabase(context)
        try {
            val target = RecipeRepository(emptyDb, images)
            val read = readTransfer(encodeTransfer(exported)) as TransferRead.Recipes
            target.importRecipes(read.recipes)

            // The import records its own version on top, so versions differ.
            assertEquals(
                exported.map { it.copy(versions = emptyList()) },
                target.exportRecipes().map { it.copy(versions = emptyList()) },
            )
            val imported = target.observeLibrary().first().first()
            assertEquals(
                listOf("Imported from JSON", "Recipe created with AI"),
                target.versions(imported.id).map { it.label },
            )
            assertEquals("", target.recipe(imported.id).chartJson)
        } finally {
            emptyDb.close()
        }
    }

    @Test
    fun history_photo_chat_and_notes_survive_an_export_import_round_trip(): Unit = runBlocking {
        val id = recipes.createRecipe(generatedRecipe())
        recipes.updateRecipe(id, RecipeDetails(title = "Green shakshuka"))
        recipes.uploadThumbnail(id, fakeJpeg(1))
        val chatDao = db.chatDao()
        fun row(role: ChatRole, status: ChatStatus, state: ChangeState, at: String, sources: String = "") =
            ChatMessageEntity(
                id = newId(),
                recipeId = id,
                role = role,
                content = "$role",
                status = status,
                changeLabel = "",
                changeState = state,
                proposalJson = "{\"secret\":1}",
                proposalBase = "base",
                sourcesJson = sources,
                createdAt = at,
            )
        val question = row(ChatRole.User, ChatStatus.Done, ChangeState.None, "2026-12-02T08:00:00.000000Z")
        val answer = row(
            ChatRole.Assistant,
            ChatStatus.Done,
            ChangeState.Ready,
            "2026-12-02T08:01:00.000000Z",
            sources = """[{"title":"Salt","url":"https://example.com/salt"}]""",
        )
        val pending = row(ChatRole.Assistant, ChatStatus.Pending, ChangeState.None, "2026-12-02T08:02:00.000000Z")
        val divider = row(ChatRole.Change, ChatStatus.Done, ChangeState.None, "2026-12-02T08:03:00.000000Z")
        listOf(question, answer, pending, divider).forEach { chatDao.insert(it) }
        val notes = NoteRepository(db, images)
        notes.insertNote(id, null, "Family loved it", photo = fakeJpeg(2))
        notes.insertNote(id, 2, "Kept from chat", chatMessageId = answer.id)

        val exported = recipes.exportRecipes()
        val entry = exported.single()

        assertEquals(listOf("user", "assistant", "change"), entry.chat.map { it.role })
        assertEquals("discarded", entry.chat[1].changeState)
        assertEquals(listOf(TransferSource("Salt", "https://example.com/salt")), entry.chat[1].sources)
        assertEquals(listOf(1L, 2L), entry.versions.map { it.version })
        assertEquals(
            Base64.getEncoder().encodeToString(fakeJpeg(1)),
            entry.photo,
        )
        assertEquals(listOf(null, 1L), entry.notes.map { it.chatMessage })
        assertEquals(Base64.getEncoder().encodeToString(fakeJpeg(2)), entry.notes[0].photo)
        assertFalse(encodeTransfer(exported).contains("secret"))

        val emptyDb = testDatabase(context)
        try {
            val target = RecipeRepository(emptyDb, images)
            val read = readTransfer(encodeTransfer(exported)) as TransferRead.Recipes
            target.importRecipes(read.recipes)

            val back = target.exportRecipes().single()
            assertEquals(entry.photo, back.photo)
            assertEquals(entry.chat, back.chat)
            assertEquals(entry.notes, back.notes)
            assertEquals(entry.versions, back.versions.take(2))
            assertEquals("Imported from JSON", back.versions.last().label)
            assertEquals(3L, back.versions.last().version)
            val importedId = target.observeLibrary().first().single().id
            assertEquals(target.recipeSnapshot(importedId), target.findVersion(importedId, 3).snapshot)
            // The proposal never travelled.
            assertTrue(emptyDb.chatDao().thread(importedId).all { it.proposalJson.isEmpty() && it.proposalBase.isEmpty() })
            assertEquals(3, emptyDb.chatDao().thread(importedId).size)
        } finally {
            emptyDb.close()
        }
    }

    @Test
    fun random_block_sequences_keep_positions_and_versions_in_sync(): Unit = runBlocking {
        checkAll(
            PropTestConfig(iterations = 15),
            Arb.long(),
            Arb.list(Arb.int(0..3), 5..25),
        ) { seed, operations ->
            val id = recipes.createRecipe(
                generatedRecipe(title = "Recipe $seed"),
                chart = ChartRecipe.fromGenerated(generatedRecipe()),
            )
            val random = Random(seed)
            var previous = recipes.recipe(id).updatedAt
            for (operation in operations) {
                val section = if (random.nextBoolean()) Section.Ingredient else Section.Step
                val current = recipes.recipe(id)
                val sectionBlocks = if (section == Section.Ingredient) {
                    current.ingredients
                } else {
                    current.steps.map { Block(it.id, Section.Step, it.position, it.text, "", "", false) }
                }
                val chosen = sectionBlocks.randomOrNull(random)
                when (operation) {
                    0 -> recipes.addBlock(
                        id,
                        section,
                        BlockEdit(
                            text = "Item ${random.nextInt(1000)}",
                            quantity = if (section == Section.Ingredient) "1" else "",
                            unit = if (section == Section.Ingredient) "g" else "",
                            stepIngredients = if (section == Section.Step) listOf("1 g thing") else emptyList(),
                        ),
                    )
                    1 -> if (chosen != null) {
                        recipes.updateBlock(id, chosen.id, BlockEdit("${chosen.text} $operation"))
                    }
                    2 -> if (chosen != null) {
                        recipes.moveBlock(
                            id,
                            chosen.id,
                            if (random.nextBoolean()) BlockMove.Up else BlockMove.Down,
                        )
                    }
                    else -> if (chosen != null) recipes.deleteBlock(id, chosen.id)
                }

                val after = recipes.recipe(id)
                assertContiguous(after.ingredients, after.steps)
                assertTrue(
                    !OffsetDateTime.parse(after.updatedAt).isBefore(OffsetDateTime.parse(previous)),
                )
                if (after.updatedAt != previous) {
                    assertEquals("block edits drop the chart", "", after.chartJson)
                }
                val newest = recipes.versions(id).first().version
                assertEquals(recipes.recipeSnapshot(id), recipes.findVersion(id, newest).snapshot)
                previous = after.updatedAt
            }
        }
    }

    private fun assertContiguous(ingredients: List<Block>, steps: List<Step>) {
        assertEquals(ingredients.size, ingredients.map { it.position }.toSet().size)
        ingredients.sortedBy { it.position }.forEachIndexed { index, block ->
            assertEquals(index.toLong(), block.position)
        }
        assertEquals(steps.size, steps.map { it.position }.toSet().size)
        steps.sortedBy { it.position }.forEachIndexed { index, step ->
            assertEquals(index.toLong(), step.position)
        }
    }
}
