package com.reciperepository.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface SourceDao {

    @Insert
    suspend fun insert(source: SourceEntity)

    @Query("SELECT * FROM recipe_sources WHERE recipe_id = :recipeId ORDER BY position")
    suspend fun forRecipe(recipeId: String): List<SourceEntity>

    /** The sources of every recipe, or just [recipeId], grouped by recipe and in position order. */
    @Query(
        """SELECT * FROM recipe_sources WHERE (:recipeId IS NULL OR recipe_id = :recipeId)
           ORDER BY recipe_id, position""",
    )
    suspend fun forExport(recipeId: String?): List<SourceEntity>
}
