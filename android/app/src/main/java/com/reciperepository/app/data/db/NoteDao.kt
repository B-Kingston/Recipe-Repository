package com.reciperepository.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface NoteDao {

    /**
     * Inserts a note unless one already holds [chatMessageId] (keeping the same
     * answer twice stores one note). A null id matches no row, so ordinary
     * notes are always inserted. Returns the rows inserted.
     */
    @Query(
        """INSERT INTO recipe_notes(id, recipe_id, version, body, photo_path, chat_message_id, created_at, updated_at)
           SELECT :id, :recipeId, :version, :body, :photoPath, :chatMessageId, :now, :now
           WHERE NOT EXISTS (SELECT 1 FROM recipe_notes
                             WHERE recipe_id = :recipeId AND chat_message_id = :chatMessageId)""",
    )
    suspend fun insertUnlessKept(
        id: String,
        recipeId: String,
        version: Long?,
        body: String,
        photoPath: String?,
        chatMessageId: String?,
        now: String,
    )

    /** Inserts a note as given, timestamps included (an import keeps the file's). */
    @Insert
    suspend fun insert(note: NoteEntity)

    /** The notes of every recipe, or just [recipeId], grouped by recipe and oldest first. */
    @Query(
        """SELECT * FROM recipe_notes WHERE (:recipeId IS NULL OR recipe_id = :recipeId)
           ORDER BY recipe_id, created_at, rowid""",
    )
    suspend fun forExport(recipeId: String?): List<NoteEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM recipe_notes WHERE recipe_id = :recipeId AND chat_message_id = :chatMessageId)")
    suspend fun hasKept(recipeId: String, chatMessageId: String): Boolean

    @Query("SELECT * FROM recipe_notes WHERE recipe_id = :recipeId ORDER BY created_at DESC, rowid DESC")
    suspend fun forRecipe(recipeId: String): List<NoteEntity>

    @Query("SELECT * FROM recipe_notes WHERE recipe_id = :recipeId ORDER BY created_at DESC, rowid DESC")
    fun observe(recipeId: String): Flow<List<NoteEntity>>

    @Query("SELECT * FROM recipe_notes WHERE id = :noteId AND recipe_id = :recipeId")
    suspend fun find(recipeId: String, noteId: String): NoteEntity?

    @Query("UPDATE recipe_notes SET body = :body, version = :version, updated_at = :now WHERE id = :noteId AND recipe_id = :recipeId")
    suspend fun update(recipeId: String, noteId: String, body: String, version: Long?, now: String): Int

    @Query("DELETE FROM recipe_notes WHERE id = :noteId AND recipe_id = :recipeId")
    suspend fun delete(recipeId: String, noteId: String): Int

    @Query("SELECT photo_path FROM recipe_notes WHERE recipe_id = :recipeId AND photo_path IS NOT NULL")
    suspend fun photoPaths(recipeId: String): List<String>

    @Query(
        """SELECT * FROM recipe_notes WHERE recipe_id = :recipeId
           ORDER BY created_at DESC, rowid DESC LIMIT :limit""",
    )
    suspend fun newest(recipeId: String, limit: Int): List<NoteEntity>

    @Query("SELECT chat_message_id FROM recipe_notes WHERE recipe_id = :recipeId AND chat_message_id IS NOT NULL")
    suspend fun keptChatAnswers(recipeId: String): List<String>
}
