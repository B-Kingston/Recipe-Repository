package com.reciperepository.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface VersionDao {

    @Insert
    suspend fun insert(version: VersionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putCounter(counter: VersionCounterEntity)

    @Query("SELECT last_version FROM recipe_version_counters WHERE recipe_id = :recipeId")
    suspend fun lastVersion(recipeId: String): Long?

    @Query("SELECT COUNT(*) FROM recipe_versions WHERE recipe_id = :recipeId")
    suspend fun count(recipeId: String): Int

    @Query(
        """SELECT version, label, created_at AS createdAt FROM recipe_versions
           WHERE recipe_id = :recipeId ORDER BY version DESC""",
    )
    suspend fun list(recipeId: String): List<VersionSummaryRow>

    @Query(
        """SELECT version, label, created_at AS createdAt FROM recipe_versions
           WHERE recipe_id = :recipeId ORDER BY version DESC""",
    )
    fun observe(recipeId: String): Flow<List<VersionSummaryRow>>

    @Query(
        """SELECT version, label, created_at AS createdAt, snapshot FROM recipe_versions
           WHERE recipe_id = :recipeId AND version = :version""",
    )
    suspend fun find(recipeId: String, version: Long): VersionDetailRow?

    /** The versions of every recipe, or just [recipeId], grouped by recipe and ascending. */
    @Query(
        """SELECT recipe_id AS recipeId, version, label, created_at AS createdAt, snapshot
           FROM recipe_versions WHERE (:recipeId IS NULL OR recipe_id = :recipeId)
           ORDER BY recipe_id, version""",
    )
    suspend fun forExport(recipeId: String?): List<VersionExportRow>

    @Query("SELECT MAX(version) FROM recipe_versions WHERE recipe_id = :recipeId")
    suspend fun maxVersion(recipeId: String): Long?

    @Query("DELETE FROM recipe_versions WHERE recipe_id = :recipeId AND version = :version")
    suspend fun delete(recipeId: String, version: Long): Int
}

data class VersionSummaryRow(val version: Long, val label: String, val createdAt: String)

data class VersionExportRow(
    val recipeId: String,
    val version: Long,
    val label: String,
    val createdAt: String,
    val snapshot: String,
)

data class VersionDetailRow(
    val version: Long,
    val label: String,
    val createdAt: String,
    val snapshot: String,
)
