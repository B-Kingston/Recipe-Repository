package com.reciperepository.app.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.repo.AnswerProposal
import com.reciperepository.app.data.repo.BlockEdit
import com.reciperepository.app.data.repo.ChatRepository
import com.reciperepository.app.data.repo.NoteRepository
import com.reciperepository.app.data.repo.RecipeDetails
import com.reciperepository.app.domain.Section
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.data.generatedRecipe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncTriggersTest {

    private lateinit var db: AppDatabase
    private lateinit var recipes: RecipeRepository
    private lateinit var notes: NoteRepository
    private lateinit var chats: ChatRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = testDatabase(context)
        val images = testImages(context)
        recipes = RecipeRepository(db, images)
        notes = NoteRepository(db, images)
        chats = ChatRepository(db, recipes)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun triggersTrackLibraryChangesAndKeepTombstones() = runBlocking {
        val recipeId = recipes.createRecipe(generatedRecipe())
        val recipeDoc = db.syncDao().doc(recipeId)
        assertNotNull(recipeDoc)
        assertEquals("recipe", recipeDoc?.kind)
        assertFalse(recipeDoc?.deleted ?: true)
        val firstSeq = recipeDoc?.seq ?: 0
        val versionIds = db.syncDao().allDocs().filter { it.kind == "version" }.map { it.docId }
        assertTrue(versionIds.isNotEmpty())
        versionIds.forEach { id -> assertEquals("version", db.syncDao().doc(id)?.kind) }

        assertTrue(recipes.updateRecipe(recipeId, RecipeDetails(title = "Shakshuka with feta")))
        recipes.addBlock(recipeId, Section.Step, BlockEdit("Simmer."))
        assertTrue((db.syncDao().doc(recipeId)?.seq ?: 0) > firstSeq)
        val versionCount = db.syncDao().allDocs().count { it.kind == "version" }
        assertTrue(versionCount >= 3)

        notes.insertNote(recipeId, null, "Less chilli.")
        val note = db.noteDao().forRecipe(recipeId).single()
        val noteDoc = db.syncDao().doc(note.id)
        assertNotNull(noteDoc)
        assertEquals("note", noteDoc?.kind)
        assertEquals(recipeId, noteDoc?.recipeId)

        val answerId = chats.startTurn(recipeId, "Can I use feta?") ?: error("no answer id")
        assertNotNull("the question syncs", db.syncDao().doc(db.chatDao().thread(recipeId).first().id))
        assertNull("a pending answer is not synced", db.syncDao().doc(answerId))
        chats.finishAnswer(recipeId, answerId, "Yes, add it at the end.", "", AnswerProposal.None)
        val finished = db.syncDao().doc(answerId)
        assertNotNull(finished)
        assertEquals("chat", finished?.kind)

        notes.deleteNote(recipeId, note.id)
        assertTrue(db.syncDao().doc(note.id)?.deleted == true)

        val allVersions = db.syncDao().allDocs().filter { it.kind == "version" }.map { it.docId }
        val chatIds = db.chatDao().thread(recipeId).map { it.id }
        recipes.deleteRecipe(recipeId)
        assertEquals(true, db.syncDao().doc(recipeId)?.deleted)
        allVersions.forEach { id -> assertEquals("version tombstone $id", true, db.syncDao().doc(id)?.deleted) }
        chatIds.forEach { id -> assertEquals("chat tombstone $id", true, db.syncDao().doc(id)?.deleted) }
        assertNotNull(db.syncDao().doc(recipeId))
    }
}
