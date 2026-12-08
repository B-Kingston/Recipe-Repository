package com.reciperepository.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface RecipeDao {

    @Transaction
    @Query("SELECT * FROM recipes")
    fun observeWithBlocks(): Flow<List<RecipeWithBlocks>>

    @Transaction
    @Query("SELECT * FROM recipes WHERE id = :id")
    fun observeWithContent(id: String): Flow<RecipeWithContent?>

    @Query("SELECT updated_at FROM recipes WHERE id = :id")
    fun observeUpdatedAt(id: String): Flow<String?>

    @Transaction
    @Query("SELECT * FROM recipes WHERE id = :id")
    suspend fun findWithContent(id: String): RecipeWithContent?

    @Query("SELECT * FROM recipes WHERE id = :id")
    suspend fun find(id: String): RecipeEntity?

    /** Every recipe, or just [id], in the order an export lists them. */
    @Query("SELECT * FROM recipes WHERE (:id IS NULL OR id = :id) ORDER BY title, id")
    suspend fun forExport(id: String?): List<RecipeEntity>

    @Insert
    suspend fun insert(recipe: RecipeEntity)

    @Query(
        """UPDATE recipes SET title = :title, plate_name = :plateName, description = :description,
           servings = :servings, prep_minutes = :prepMinutes, cook_minutes = :cookMinutes,
           updated_at = :updatedAt WHERE id = :id""",
    )
    suspend fun updateDetails(
        id: String,
        title: String,
        plateName: String,
        description: String,
        servings: Long?,
        prepMinutes: Long?,
        cookMinutes: Long?,
        updatedAt: String,
    ): Int

    @Query("UPDATE recipes SET chart_json = '' WHERE id = :id")
    suspend fun invalidateChart(id: String)

    @Query("UPDATE recipes SET updated_at = :updatedAt WHERE id = :id")
    suspend fun touch(id: String, updatedAt: String)

    @Query("UPDATE recipes SET folder = :folder, cuisine = :cuisine WHERE id = :id")
    suspend fun updatePin(id: String, folder: String, cuisine: String): Int

    @Query("UPDATE recipes SET thumbnail_path = :path WHERE id = :id")
    suspend fun updateThumbnailPath(id: String, path: String?): Int

    @Query("DELETE FROM recipes WHERE id = :id")
    suspend fun delete(id: String): Int
}
