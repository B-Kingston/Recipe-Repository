package com.reciperepository.app.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.fakeJpeg
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.data.db.AppDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoteRepositoryTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var images: ImageStore
    private lateinit var recipes: RecipeRepository
    private lateinit var chats: ChatRepository
    private lateinit var notes: NoteRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        images = testImages(context)
        recipes = RecipeRepository(db, images)
        chats = ChatRepository(db, recipes)
        notes = NoteRepository(db, images)
    }

    @After
    fun tearDown() {
        db.close()
        clearImages(context)
    }

    @Test
    fun notes_keep_their_photo_and_a_chat_answer_is_kept_once(): Unit = runBlocking {
        val recipeId = recipes.createRecipe(generatedRecipe())
        notes.insertNote(recipeId, null, "  Too salty with a whole stock cube.  ", photo = fakeJpeg(1))
        assertEquals(1, notes.observeNotes(recipeId).first().size)
        val first = notes.notes(recipeId).single()
        assertEquals("Too salty with a whole stock cube.", first.body)
        val firstPhoto = requireNotNull(first.photoPath)
        assertTrue(images.file(firstPhoto)?.exists() == true)

        notes.updateNote(recipeId, first.id, "Halve the stock cube.", version = 1)
        val edited = notes.findNote(recipeId, first.id)
        assertEquals("Halve the stock cube.", edited.body)
        assertEquals(1L, edited.version)

        notes.insertNote(recipeId, null, "Crisp edges next time.", photo = fakeJpeg(2))
        assertEquals(2, notes.notes(recipeId).size)
        val second = notes.notes(recipeId).first { it.photoPath != firstPhoto }
        assertTrue(images.file(requireNotNull(second.photoPath))?.exists() == true)

        val answer = requireNotNull(chats.startTurn(recipeId, "How do I fix it?"))
        chats.finishAnswer(
            recipeId,
            answer,
            "Next time: halve the stock cube.",
            sourcesJson = "",
            proposal = AnswerProposal.None,
        )
        assertEquals("Next time: halve the stock cube.", chats.answerText(recipeId, answer))
        notes.keepChatAnswer(recipeId, answer, "Next time: halve the stock cube.")
        notes.keepChatAnswer(recipeId, answer, "Next time: halve the stock cube.")
        assertEquals(3, notes.notes(recipeId).size)
        assertEquals(setOf(answer), notes.keptChatAnswers(recipeId))
        assertEquals(1, notes.chatNotes(recipeId, 1).size)
        assertTrue(notes.chatNotes(recipeId, 40).any { it.body == "Next time: halve the stock cube." })
        assertTrue(
            runCatching { notes.keepChatAnswer(recipeId, "missing", "Body") }
                .exceptionOrNull() is DataError.NotFound,
        )

        notes.insertNote(recipeId, null, "Text only")
        val textOnly = notes.notes(recipeId).first { it.photoPath == null }
        notes.deleteNote(recipeId, first.id)
        assertFalse(images.file(firstPhoto)?.exists() == true)
        assertTrue(runCatching { notes.findNote(recipeId, first.id) }.exceptionOrNull() is DataError.NotFound)

        assertTrue(
            runCatching { notes.insertNote(recipeId, null, "   ") }
                .exceptionOrNull() is DataError.Invalid,
        )
        assertTrue(
            runCatching { notes.insertNote(recipeId, 0, "Body") }
                .exceptionOrNull() is DataError.Invalid,
        )
        assertTrue(
            runCatching { notes.updateNote(recipeId, textOnly.id, "", null) }
                .exceptionOrNull() is DataError.Invalid,
        )
        notes.updateNote(recipeId, second.id, "", null)
        assertEquals("", notes.findNote(recipeId, second.id).body)

        val secondPhoto = requireNotNull(second.photoPath)
        recipes.deleteRecipe(recipeId)
        assertTrue(notes.notes(recipeId).isEmpty())
        assertFalse(images.file(secondPhoto)?.exists() == true)
    }
}
