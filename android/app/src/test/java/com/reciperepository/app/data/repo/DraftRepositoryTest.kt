package com.reciperepository.app.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.fakeJpeg
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.DraftEntity
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.stamp
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DraftRepositoryTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var images: ImageStore
    private lateinit var recipes: RecipeRepository
    private lateinit var drafts: DraftRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        images = testImages(context)
        recipes = RecipeRepository(db, images)
        drafts = DraftRepository(db, images, recipes)
    }

    @After
    fun tearDown() {
        db.close()
        clearImages(context)
    }

    @Test
    fun drafts_expire_and_apply_into_a_new_recipe_with_the_chosen_photo(): Unit = runBlocking {
        val id = drafts.createDraft(
            generatedRecipe(),
            listOf(Source("Reel", "https://www.instagram.com/reel/AbCdEf123/")),
            evidenceJson = "{\"caption\":\"eggs\"}",
        )
        val draft = drafts.findDraft(id)
        assertEquals("Shakshuka", draft.recipe.title)
        assertEquals(3, draft.recipe.steps.size)
        assertEquals("https://www.instagram.com/reel/AbCdEf123/", draft.sources.single().url)
        assertEquals("{\"caption\":\"eggs\"}", draft.evidenceJson)

        drafts.storeThumbnails(id, listOf(ThumbCandidate(3, fakeJpeg(1)), ThumbCandidate(9, fakeJpeg(2))))
        val candidates = drafts.thumbnails(id)
        assertEquals(listOf(0, 1), candidates.map { it.index })
        assertTrue(requireNotNull(images.file(candidates[0].imagePath)).exists())

        val expiredId = insertExpiredDraft()
        drafts.storeThumbnails(expiredId, listOf(ThumbCandidate(1, fakeJpeg(3))))
        val expiredPhoto = db.draftDao().thumbnails(expiredId).single().imagePath
        assertTrue(runCatching { drafts.findDraft(expiredId) }.exceptionOrNull() is DataError.NotFound)
        assertEquals(1, drafts.deleteExpired())
        assertNull(db.draftDao().findAny(expiredId))
        assertFalse(requireNotNull(images.file(expiredPhoto)).exists())

        val recipeId = drafts.applyDraft(id, thumbnailIndex = 1)
        assertTrue(runCatching { drafts.findDraft(id) }.exceptionOrNull() is DataError.NotFound)
        val recipe = recipes.recipe(recipeId)
        assertEquals("Shakshuka", recipe.title)
        assertEquals(candidates[1].imagePath, recipe.thumbnailPath)
        assertTrue(requireNotNull(images.file(candidates[1].imagePath)).exists())
        assertFalse(requireNotNull(images.file(candidates[0].imagePath)).exists())
        assertEquals(3, recipe.ingredients.size)
        assertEquals(3, recipe.steps.size)
        assertEquals("https://www.instagram.com/reel/AbCdEf123/", recipe.sources.single().url)
        assertTrue(recipe.chartJson.isNotEmpty())
        assertEquals(listOf("Recipe created with AI"), recipes.versions(recipeId).map { it.label })
        assertTrue(db.searchDao().search("tomatoes").any { it.recipeId == recipeId })
        assertTrue(
            runCatching { drafts.applyDraft(id) }.exceptionOrNull() is DataError.NotFound,
        )

        val cancelled = drafts.createDraft(generatedRecipe(title = "Dal"), emptyList())
        drafts.storeThumbnails(cancelled, listOf(ThumbCandidate(2, fakeJpeg(4))))
        val cancelledPhoto = drafts.thumbnails(cancelled).single().imagePath
        drafts.cancel(cancelled)
        assertTrue(runCatching { drafts.findDraft(cancelled) }.exceptionOrNull() is DataError.NotFound)
        assertFalse(requireNotNull(images.file(cancelledPhoto)).exists())
    }

    private suspend fun insertExpiredDraft(): String {
        val now = Instant.now()
        val id = "expired-draft"
        db.draftDao().insert(
            DraftEntity(
                id = id,
                recipeJson = AppJson.encodeToString(generatedRecipe(title = "Old draft")),
                sourcesJson = "[]",
                evidenceJson = "",
                createdAt = stamp(now.minusSeconds(7200)),
                expiresAt = stamp(now.minusSeconds(3600)),
            ),
        )
        return id
    }
}
