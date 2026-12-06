package com.reciperepository.app.data.db

import androidx.room.Embedded
import androidx.room.Relation

/** A library row with every block, read in one transaction. */
data class RecipeWithBlocks(
    @Embedded val recipe: RecipeEntity,
    @Relation(parentColumn = "id", entityColumn = "recipe_id")
    val blocks: List<BlockEntity>,
)

/** One recipe with its blocks (each with its step ingredients) and sources. */
data class RecipeWithContent(
    @Embedded val recipe: RecipeEntity,
    @Relation(entity = BlockEntity::class, parentColumn = "id", entityColumn = "recipe_id")
    val blocks: List<BlockWithIngredients>,
    @Relation(parentColumn = "id", entityColumn = "recipe_id")
    val sources: List<SourceEntity>,
)

data class BlockWithIngredients(
    @Embedded val block: BlockEntity,
    @Relation(parentColumn = "id", entityColumn = "step_id")
    val stepIngredients: List<StepIngredientEntity>,
)

data class StepUseRow(val stepId: String, val text: String)
