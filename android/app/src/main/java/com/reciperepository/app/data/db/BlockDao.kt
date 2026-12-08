package com.reciperepository.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.reciperepository.app.domain.Section

@Dao
interface BlockDao {

    @Insert
    suspend fun insert(block: BlockEntity)

    @Query("SELECT * FROM recipe_blocks WHERE recipe_id = :recipeId ORDER BY section, position")
    suspend fun blocks(recipeId: String): List<BlockEntity>

    /** The blocks of every recipe, or just [recipeId], grouped by recipe and in position order. */
    @Query(
        """SELECT * FROM recipe_blocks WHERE (:recipeId IS NULL OR recipe_id = :recipeId)
           ORDER BY recipe_id, section, position""",
    )
    suspend fun forExport(recipeId: String?): List<BlockEntity>

    /** The step ingredient lines of every recipe, or just [recipeId], in position order. */
    @Query(
        """SELECT s.step_id AS stepId, s.text AS text FROM recipe_step_ingredients s
           JOIN recipe_blocks b ON b.id = s.step_id
           WHERE (:recipeId IS NULL OR b.recipe_id = :recipeId)
           ORDER BY s.step_id, s.position""",
    )
    suspend fun stepUsesForExport(recipeId: String?): List<StepUseRow>

    @Query("SELECT * FROM recipe_blocks WHERE id = :blockId AND recipe_id = :recipeId")
    suspend fun find(recipeId: String, blockId: String): BlockEntity?

    @Query(
        """SELECT COALESCE(MAX(position) + 1, 0) FROM recipe_blocks
           WHERE recipe_id = :recipeId AND section = :section""",
    )
    suspend fun nextPosition(recipeId: String, section: Section): Long

    @Query(
        """SELECT id FROM recipe_blocks
           WHERE recipe_id = :recipeId AND section = :section AND position = :position""",
    )
    suspend fun idAt(recipeId: String, section: Section, position: Long): String?

    @Query("UPDATE recipe_blocks SET position = :position WHERE id = :blockId")
    suspend fun setPosition(blockId: String, position: Long)

    @Query(
        """UPDATE recipe_blocks SET position = -1 - position
           WHERE recipe_id = :recipeId AND section = :section""",
    )
    suspend fun parkSection(recipeId: String, section: Section)

    @Query("UPDATE recipe_blocks SET text = :text, quantity = :quantity, unit = :unit, optional = :optional WHERE id = :blockId")
    suspend fun updateFields(blockId: String, text: String, quantity: String, unit: String, optional: Boolean)

    @Query("UPDATE recipe_blocks SET position = :position, text = :text WHERE id = :blockId")
    suspend fun updateStepText(blockId: String, position: Long, text: String)

    @Query("DELETE FROM recipe_blocks WHERE id = :blockId")
    suspend fun delete(blockId: String)

    @Query("DELETE FROM recipe_blocks WHERE recipe_id = :recipeId")
    suspend fun deleteForRecipe(recipeId: String)

    @Query(
        """SELECT s.step_id AS stepId, s.text AS text FROM recipe_step_ingredients s
           JOIN recipe_blocks b ON b.id = s.step_id
           WHERE b.recipe_id = :recipeId ORDER BY s.step_id, s.position""",
    )
    suspend fun stepUsesForRecipe(recipeId: String): List<StepUseRow>

    @Query("SELECT text FROM recipe_step_ingredients WHERE step_id = :stepId ORDER BY position")
    suspend fun stepUses(stepId: String): List<String>

    @Insert
    suspend fun insertStepUses(uses: List<StepIngredientEntity>)

    @Query("DELETE FROM recipe_step_ingredients WHERE step_id = :stepId")
    suspend fun deleteStepUses(stepId: String)
}
