package com.reciperepository.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions

/**
 * The library's full-text index, kept in step with every recipe write by
 * RecipeRepository. The ingredient and step columns hold the searchable text
 * of their blocks; the search package builds MATCH queries and ranks hits from
 * matchinfo. recipe_id is stored but not indexed, so an id's UUID fragments
 * never match a word, and unicode61 case-folds non-ASCII text.
 */
@Fts4(
    notIndexed = ["recipe_id"],
    tokenizer = FtsOptions.TOKENIZER_UNICODE61,
)
@Entity(tableName = "recipe_search")
data class RecipeSearchEntity(
    @ColumnInfo(name = "recipe_id") val recipeId: String,
    val title: String,
    @ColumnInfo(name = "plate_name") val plateName: String,
    val description: String,
    val ingredients: String,
    val steps: String,
    val cuisine: String,
)
