package com.reciperepository.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4

/**
 * The library's full-text index, kept in step with every recipe write by
 * RecipeRepository. The ingredient and step columns hold the searchable text
 * of their blocks; the search package builds MATCH queries and ranks hits from
 * matchinfo.
 */
@Fts4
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
