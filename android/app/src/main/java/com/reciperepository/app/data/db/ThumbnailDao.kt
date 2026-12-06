package com.reciperepository.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ThumbnailDao {

    @Query("SELECT * FROM recipe_thumbnail_candidates WHERE recipe_id = :recipeId ORDER BY idx")
    suspend fun forRecipe(recipeId: String): List<ThumbnailCandidateEntity>

    @Query("SELECT * FROM recipe_thumbnail_candidates WHERE recipe_id = :recipeId ORDER BY idx")
    fun observe(recipeId: String): Flow<List<ThumbnailCandidateEntity>>

    @Query("SELECT * FROM recipe_thumbnail_candidates WHERE recipe_id = :recipeId AND idx = :idx")
    suspend fun find(recipeId: String, idx: Int): ThumbnailCandidateEntity?

    @Insert
    suspend fun insert(candidates: List<ThumbnailCandidateEntity>)

    @Query("DELETE FROM recipe_thumbnail_candidates WHERE recipe_id = :recipeId")
    suspend fun deleteForRecipe(recipeId: String)
}
