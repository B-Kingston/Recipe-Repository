package com.reciperepository.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface DraftDao {

    @Insert
    suspend fun insert(draft: DraftEntity)

    @Query("SELECT * FROM ai_drafts WHERE id = :id AND expires_at >= :now")
    suspend fun find(id: String, now: String): DraftEntity?

    @Query("SELECT * FROM ai_drafts WHERE id = :id")
    suspend fun findAny(id: String): DraftEntity?

    @Query("SELECT id FROM ai_drafts WHERE expires_at < :now")
    suspend fun expired(now: String): List<String>

    @Query("DELETE FROM ai_drafts WHERE id IN (:ids)")
    suspend fun deleteAll(ids: List<String>): Int

    @Query("DELETE FROM ai_drafts WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("SELECT * FROM draft_thumbnails WHERE draft_id = :draftId ORDER BY idx")
    suspend fun thumbnails(draftId: String): List<DraftThumbnailEntity>

    @Query("SELECT * FROM draft_thumbnails WHERE draft_id = :draftId AND idx = :idx")
    suspend fun thumbnail(draftId: String, idx: Int): DraftThumbnailEntity?

    @Insert
    suspend fun insertThumbnails(thumbnails: List<DraftThumbnailEntity>)

    @Query("DELETE FROM draft_thumbnails WHERE draft_id = :draftId")
    suspend fun deleteThumbnails(draftId: String)

    @Query("DELETE FROM draft_thumbnails WHERE draft_id IN (:draftIds)")
    suspend fun deleteThumbnailsForDrafts(draftIds: List<String>)

    @Query("SELECT image_path FROM draft_thumbnails WHERE draft_id IN (:draftIds)")
    suspend fun thumbnailPaths(draftIds: List<String>): List<String>
}
