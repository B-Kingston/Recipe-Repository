package com.reciperepository.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** A changed document waiting to be pushed, with its last hub rev (0 for new). */
data class PendingDoc(
    @androidx.room.ColumnInfo(name = "doc_id") val docId: String,
    val kind: String,
    @androidx.room.ColumnInfo(name = "recipe_id") val recipeId: String,
    val seq: Long,
    val deleted: Boolean,
    @androidx.room.ColumnInfo(name = "hubRev") val hubRev: Long,
)

@Dao
interface SyncDao {

    @Query("SELECT seq FROM sync_counter WHERE id = 1")
    suspend fun counter(): Long

    @Query("SELECT MAX(seq) FROM sync_docs")
    fun observeMaxSeq(): Flow<Long?>

    @Query("SELECT * FROM sync_docs WHERE doc_id = :id")
    suspend fun doc(id: String): SyncDocEntity?

    @Query("SELECT seq FROM sync_docs WHERE doc_id = :id")
    suspend fun docSeq(id: String): Long?

    @Query("SELECT doc_id FROM sync_docs WHERE seq > :since")
    suspend fun docsSince(since: Long): List<String>

    @Query(
        """SELECT sd.doc_id, sd.kind, sd.recipe_id, sd.seq, sd.deleted,
                  COALESCE(ld.hub_rev, 0) AS hubRev
           FROM sync_docs sd LEFT JOIN link_docs ld ON ld.doc_id = sd.doc_id
           WHERE sd.seq > COALESCE(ld.applied_seq, 0)
           ORDER BY CASE sd.kind WHEN 'recipe' THEN 0 WHEN 'version' THEN 1 WHEN 'chat' THEN 2 ELSE 3 END,
                    sd.seq, sd.doc_id""",
    )
    suspend fun pendingPush(): List<PendingDoc>

    @Query("SELECT * FROM sync_docs ORDER BY seq, doc_id")
    suspend fun allDocs(): List<SyncDocEntity>

    @Query("UPDATE sync_counter SET seq = seq + 1 WHERE id = 1")
    suspend fun bumpCounter()

    @Query(
        """INSERT OR IGNORE INTO sync_docs(doc_id, kind, recipe_id, seq, deleted)
           VALUES (:docId, :kind, :recipeId, :seq, :deleted)""",
    )
    suspend fun insertDocIgnore(docId: String, kind: String, recipeId: String, seq: Long, deleted: Boolean)

    @Query(
        """UPDATE sync_docs SET kind = :kind, recipe_id = :recipeId, seq = :seq, deleted = :deleted
           WHERE doc_id = :docId""",
    )
    suspend fun updateDoc(docId: String, kind: String, recipeId: String, seq: Long, deleted: Boolean)

    /** Local wipe: drop tombstones and reset the feed. */
    @Query("DELETE FROM sync_docs")
    suspend fun clearDocs()

    @Query("UPDATE sync_counter SET seq = 0 WHERE id = 1")
    suspend fun resetCounter()

    // ---- link_state ----

    @Query("SELECT * FROM link_state WHERE id = 1")
    suspend fun linkState(): LinkStateEntity?

    @Query("SELECT * FROM link_state WHERE id = 1")
    fun observeLinkState(): Flow<LinkStateEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putLinkState(state: LinkStateEntity)

    @Query("DELETE FROM link_state")
    suspend fun clearLinkState()

    // ---- link_docs ----

    @Query("SELECT * FROM link_docs WHERE doc_id = :id")
    suspend fun linkDoc(id: String): LinkDocEntity?

    @Query("SELECT * FROM link_docs")
    suspend fun allLinkDocs(): List<LinkDocEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putLinkDoc(doc: LinkDocEntity)

    @Query("DELETE FROM link_docs")
    suspend fun clearLinkDocs()

    // ---- raw helpers used by sync apply/wipe ----

    @Query("SELECT * FROM recipes WHERE id = :id")
    suspend fun recipe(id: String): RecipeEntity?

    @Query("SELECT * FROM recipe_versions WHERE id = :id")
    suspend fun version(id: String): VersionEntity?

    @Query("SELECT * FROM recipe_versions WHERE recipe_id = :recipeId AND version = :number")
    suspend fun versionByNumber(recipeId: String, number: Long): VersionEntity?

    @Query("SELECT * FROM recipe_versions WHERE recipe_id = :recipeId ORDER BY version")
    suspend fun versionsForRecipe(recipeId: String): List<VersionEntity>

    @Query("SELECT * FROM recipe_notes WHERE id = :id")
    suspend fun note(id: String): NoteEntity?

    @Query("SELECT * FROM recipe_chat_messages WHERE id = :id")
    suspend fun chat(id: String): ChatMessageEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM recipe_chat_messages WHERE id = :id)")
    suspend fun chatExists(id: String): Boolean

    @Query("SELECT MAX(version) FROM recipe_versions WHERE recipe_id = :recipeId")
    suspend fun maxVersion(recipeId: String): Long?

    @Query("SELECT last_version FROM recipe_version_counters WHERE recipe_id = :recipeId")
    suspend fun counterFor(recipeId: String): Long?

    @Query(
        """INSERT INTO recipe_version_counters(recipe_id, last_version) VALUES (:recipeId, :number)
           ON CONFLICT(recipe_id) DO UPDATE SET last_version = MAX(last_version, excluded.last_version)""",
    )
    suspend fun raiseVersionCounter(recipeId: String, number: Long)

    @Query(
        """INSERT OR IGNORE INTO recipes(
             id, title, description, servings, prep_minutes, cook_minutes, created_at, updated_at,
             chart_json, plate_name, folder, cuisine, thumbnail_path, serving_choices_json)
           VALUES (:id, :title, :description, :servings, :prepMinutes, :cookMinutes, :createdAt, :updatedAt,
             :chartJson, :plateName, :folder, :cuisine, :thumbnailPath, :servingChoicesJson)""",
    )
    suspend fun insertRecipeIgnore(
        id: String,
        title: String,
        description: String,
        servings: Long?,
        prepMinutes: Long?,
        cookMinutes: Long?,
        createdAt: String,
        updatedAt: String,
        chartJson: String,
        plateName: String,
        folder: String,
        cuisine: String,
        thumbnailPath: String?,
        servingChoicesJson: String,
    )

    @Query(
        """UPDATE recipes SET title = :title, description = :description, servings = :servings,
             prep_minutes = :prepMinutes, cook_minutes = :cookMinutes, created_at = :createdAt,
             updated_at = :updatedAt, chart_json = :chartJson, plate_name = :plateName,
             folder = :folder, cuisine = :cuisine, thumbnail_path = :thumbnailPath,
             serving_choices_json = :servingChoicesJson
           WHERE id = :id""",
    )
    suspend fun updateRecipeSync(
        id: String,
        title: String,
        description: String,
        servings: Long?,
        prepMinutes: Long?,
        cookMinutes: Long?,
        createdAt: String,
        updatedAt: String,
        chartJson: String,
        plateName: String,
        folder: String,
        cuisine: String,
        thumbnailPath: String?,
        servingChoicesJson: String,
    )

    @Query(
        """INSERT OR IGNORE INTO recipe_versions(id, recipe_id, version, label, snapshot, created_at)
           VALUES (:id, :recipeId, :version, :label, :snapshot, :createdAt)""",
    )
    suspend fun insertVersionIgnore(id: String, recipeId: String, version: Long, label: String, snapshot: String, createdAt: String)

    @Query(
        """UPDATE recipe_versions SET recipe_id = :recipeId, version = :version, label = :label,
             snapshot = :snapshot, created_at = :createdAt WHERE id = :id""",
    )
    suspend fun updateVersionSync(id: String, recipeId: String, version: Long, label: String, snapshot: String, createdAt: String)

    @Query("DELETE FROM recipe_versions WHERE id = :id")
    suspend fun deleteVersionById(id: String)

    @Query("UPDATE recipe_notes SET version = :version, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateNoteVersion(id: String, version: Long, updatedAt: String)

    @Query(
        """INSERT OR IGNORE INTO recipe_notes(id, recipe_id, version, body, photo_path, chat_message_id, created_at, updated_at)
           VALUES (:id, :recipeId, :version, :body, :photoPath, :chatMessageId, :createdAt, :updatedAt)""",
    )
    suspend fun insertNoteIgnore(
        id: String,
        recipeId: String,
        version: Long?,
        body: String,
        photoPath: String?,
        chatMessageId: String?,
        createdAt: String,
        updatedAt: String,
    )

    @Query(
        """UPDATE recipe_notes SET recipe_id = :recipeId, version = :version, body = :body,
             photo_path = :photoPath, chat_message_id = :chatMessageId,
             created_at = :createdAt, updated_at = :updatedAt WHERE id = :id""",
    )
    suspend fun updateNoteSync(
        id: String,
        recipeId: String,
        version: Long?,
        body: String,
        photoPath: String?,
        chatMessageId: String?,
        createdAt: String,
        updatedAt: String,
    )

    @Query("DELETE FROM recipe_notes WHERE id = :id")
    suspend fun deleteNoteById(id: String)

    @Query(
        """INSERT OR IGNORE INTO recipe_chat_messages(
             id, recipe_id, role, content, status, change_label, change_state,
             proposal_json, proposal_base, sources_json, created_at)
           VALUES (:id, :recipeId, :role, :content, :status, :changeLabel, :changeState,
             :proposalJson, :proposalBase, :sourcesJson, :createdAt)""",
    )
    suspend fun insertChatIgnore(
        id: String,
        recipeId: String,
        role: String,
        content: String,
        status: String,
        changeLabel: String,
        changeState: String,
        proposalJson: String,
        proposalBase: String,
        sourcesJson: String,
        createdAt: String,
    )

    @Query(
        """UPDATE recipe_chat_messages SET recipe_id = :recipeId, role = :role, content = :content,
             status = :status, change_label = :changeLabel, change_state = :changeState,
             proposal_json = :proposalJson, proposal_base = :proposalBase,
             sources_json = :sourcesJson, created_at = :createdAt WHERE id = :id""",
    )
    suspend fun updateChatSync(
        id: String,
        recipeId: String,
        role: String,
        content: String,
        status: String,
        changeLabel: String,
        changeState: String,
        proposalJson: String,
        proposalBase: String,
        sourcesJson: String,
        createdAt: String,
    )

    @Query("DELETE FROM recipe_chat_messages WHERE id = :id")
    suspend fun deleteChatById(id: String)

    @Query("DELETE FROM recipe_sources WHERE recipe_id = :recipeId")
    suspend fun deleteSourcesForRecipe(recipeId: String)

    @Query("DELETE FROM recipes")
    suspend fun deleteAllRecipes()

    @Query("DELETE FROM ai_drafts")
    suspend fun deleteAllDrafts()

    @Query("DELETE FROM draft_thumbnails")
    suspend fun deleteAllDraftThumbnails()

    @Query("DELETE FROM recipe_thumbnail_candidates")
    suspend fun deleteAllThumbnailCandidates()

    @Query("SELECT thumbnail_path FROM recipes WHERE thumbnail_path IS NOT NULL")
    suspend fun allRecipePhotos(): List<String>

    @Query("SELECT photo_path FROM recipe_notes WHERE photo_path IS NOT NULL")
    suspend fun allNotePhotos(): List<String>
}
