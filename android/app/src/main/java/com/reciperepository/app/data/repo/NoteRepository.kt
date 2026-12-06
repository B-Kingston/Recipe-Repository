package com.reciperepository.app.data.repo

import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.NoteEntity
import com.reciperepository.app.domain.charCount
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.domain.trimUnicode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** The most characters a note may have. */
const val MAX_NOTE_CHARS: Int = 4000

/** One of the cook's notes: text, a photo, or both, about a recipe or a version. */
data class Note(
    val id: String,
    val version: Long?,
    val body: String,
    val photoPath: String?,
    val chatMessageId: String?,
    val createdAt: String,
) {
    val time: String get() = displayTimestamp(createdAt)
}

/** A note as the chat's tools read it. */
data class ChatNote(
    val version: Long?,
    val body: String,
    val photoPath: String?,
    val createdAt: String,
) {
    val time: String get() = displayTimestamp(createdAt)
}

/**
 * The cook's notes on recipes, and keeping a chat answer as one. Ports
 * src/notes.rs and the persistence half of src/recipes.rs: text and photo are
 * checked here (the server's CHECK), and a chat answer is kept once.
 */
class NoteRepository(
    private val db: AppDatabase,
    private val images: ImageStore,
) {
    private val notes = db.noteDao()
    private val chats = db.chatDao()
    private val recipes = db.recipeDao()

    fun observeNotes(recipeId: String): Flow<List<Note>> =
        notes.observe(recipeId).map { rows -> rows.map { it.toNote() } }

    suspend fun notes(recipeId: String): List<Note> =
        notes.forRecipe(recipeId).map { it.toNote() }

    suspend fun findNote(recipeId: String, noteId: String): Note =
        (notes.find(recipeId, noteId) ?: throw DataError.NotFound).toNote()

    /**
     * Stores a note about the whole recipe or one version. [photo] must already
     * be a normalised JPEG; keeping the same chat answer twice stores one note.
     */
    suspend fun insertNote(
        recipeId: String,
        version: Long?,
        body: String,
        photo: ByteArray? = null,
        chatMessageId: String? = null,
    ) {
        requireVersion(version)
        val text = noteBody(body)
        if (text.isEmpty() && photo == null) {
            throw DataError.Invalid("Write a note or choose a photo.")
        }
        if (recipes.find(recipeId) == null) throw DataError.NotFound
        if (chatMessageId != null && notes.hasKept(recipeId, chatMessageId)) return
        val photoPath = photo?.let { images.store(it) }
        try {
            notes.insertUnlessKept(
                id = newId(),
                recipeId = recipeId,
                version = version,
                body = text,
                photoPath = photoPath,
                chatMessageId = chatMessageId,
                now = stamp(),
            )
        } catch (error: Throwable) {
            if (photoPath != null) images.delete(listOf(photoPath))
            throw error
        }
    }

    /** Changes a note's text and what it is about; its photo stays. */
    suspend fun updateNote(recipeId: String, noteId: String, body: String, version: Long?) {
        requireVersion(version)
        val note = notes.find(recipeId, noteId) ?: throw DataError.NotFound
        val text = noteBody(body)
        if (text.isEmpty() && note.photoPath == null) {
            throw DataError.Invalid("A note without a photo needs some text. Delete it instead.")
        }
        if (notes.update(recipeId, noteId, text, version, stamp()) == 0) {
            throw DataError.NotFound
        }
    }

    suspend fun deleteNote(recipeId: String, noteId: String) {
        val note = notes.find(recipeId, noteId) ?: throw DataError.NotFound
        if (notes.delete(recipeId, noteId) == 0) throw DataError.NotFound
        note.photoPath?.let { images.delete(listOf(it)) }
    }

    /** The newest notes on a recipe, for the chat's tools. */
    suspend fun chatNotes(recipeId: String, limit: Int): List<ChatNote> =
        notes.newest(recipeId, limit).map {
            ChatNote(it.version, it.body, it.photoPath, it.createdAt)
        }

    /** The chat answers in a thread that were kept as notes. */
    suspend fun keptChatAnswers(recipeId: String): Set<String> =
        notes.keptChatAnswers(recipeId).toSet()

    /**
     * Keeps an already clipped finished chat answer as a note on the whole
     * recipe, once.
     */
    suspend fun keepChatAnswer(recipeId: String, messageId: String, body: String) {
        chats.answerText(recipeId, messageId) ?: throw DataError.NotFound
        insertNote(
            recipeId = recipeId,
            version = null,
            body = body,
            chatMessageId = messageId,
        )
    }

    private fun noteBody(raw: String): String {
        val body = raw.trimUnicode().replace("\r\n", "\n")
        if (body.charCount() > MAX_NOTE_CHARS) {
            throw DataError.Invalid("Keep a note under $MAX_NOTE_CHARS characters.")
        }
        return body
    }

    private fun requireVersion(version: Long?) {
        if (version != null && version <= 0) {
            throw DataError.Invalid("Choose what the note is about.")
        }
    }

    private fun NoteEntity.toNote(): Note =
        Note(id, version, body, photoPath, chatMessageId, createdAt)

}
