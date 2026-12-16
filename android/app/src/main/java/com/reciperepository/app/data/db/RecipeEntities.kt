package com.reciperepository.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.reciperepository.app.domain.Section

/*
 * The recipe tables from migrations/0001-0028 with every user_id (one local user)
 * and recipes.shared (no groups) dropped. Dish photos and note photos are files:
 * the tables keep their paths.
 */

@Entity(tableName = "recipes", indices = [Index(value = ["updated_at"])])
data class RecipeEntity(
    @PrimaryKey val id: String,
    val title: String,
    @ColumnInfo(defaultValue = "''") val description: String,
    val servings: Long?,
    @ColumnInfo(name = "prep_minutes") val prepMinutes: Long?,
    @ColumnInfo(name = "cook_minutes") val cookMinutes: Long?,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "updated_at") val updatedAt: String,
    @ColumnInfo(name = "chart_json", defaultValue = "''") val chartJson: String,
    @ColumnInfo(name = "plate_name", defaultValue = "''") val plateName: String,
    @ColumnInfo(defaultValue = "''") val folder: String,
    @ColumnInfo(defaultValue = "''") val cuisine: String,
    @ColumnInfo(name = "thumbnail_path") val thumbnailPath: String?,
    @ColumnInfo(name = "serving_choices_json", defaultValue = "''") val servingChoicesJson: String = "",
)

@Entity(
    tableName = "recipe_blocks",
    foreignKeys = [
        ForeignKey(
            entity = RecipeEntity::class,
            parentColumns = ["id"],
            childColumns = ["recipe_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["recipe_id", "section", "position"], unique = true)],
)
data class BlockEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "recipe_id") val recipeId: String,
    val section: Section,
    val position: Long,
    @ColumnInfo(defaultValue = "''") val text: String,
    @ColumnInfo(defaultValue = "''") val quantity: String,
    @ColumnInfo(defaultValue = "''") val unit: String,
    @ColumnInfo(defaultValue = "0") val optional: Boolean,
)

@Entity(
    tableName = "recipe_step_ingredients",
    foreignKeys = [
        ForeignKey(
            entity = BlockEntity::class,
            parentColumns = ["id"],
            childColumns = ["step_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["step_id", "position"], unique = true)],
)
data class StepIngredientEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "step_id") val stepId: String,
    val position: Long,
    val text: String,
)

@Entity(
    tableName = "recipe_sources",
    foreignKeys = [
        ForeignKey(
            entity = RecipeEntity::class,
            parentColumns = ["id"],
            childColumns = ["recipe_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["recipe_id", "position"], unique = true),
        Index(value = ["recipe_id", "url"], unique = true),
    ],
)
data class SourceEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "recipe_id") val recipeId: String,
    val position: Long,
    @ColumnInfo(defaultValue = "''") val title: String,
    val url: String,
)

@Entity(
    tableName = "recipe_versions",
    foreignKeys = [
        ForeignKey(
            entity = RecipeEntity::class,
            parentColumns = ["id"],
            childColumns = ["recipe_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["recipe_id", "version"], unique = true)],
)
data class VersionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "recipe_id") val recipeId: String,
    val version: Long,
    @ColumnInfo(defaultValue = "''") val label: String,
    val snapshot: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
)

@Entity(
    tableName = "recipe_version_counters",
    foreignKeys = [
        ForeignKey(
            entity = RecipeEntity::class,
            parentColumns = ["id"],
            childColumns = ["recipe_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class VersionCounterEntity(
    @PrimaryKey @ColumnInfo(name = "recipe_id") val recipeId: String,
    @ColumnInfo(name = "last_version") val lastVersion: Long,
)

// No foreign key, as on the server: a frame run can outlive its recipe, so the
// repository deletes the rows with the recipe.
@Entity(tableName = "recipe_thumbnail_candidates", primaryKeys = ["recipe_id", "idx"])
data class ThumbnailCandidateEntity(
    @ColumnInfo(name = "recipe_id") val recipeId: String,
    val idx: Int,
    val seconds: Long,
    @ColumnInfo(name = "image_path") val imagePath: String,
)
