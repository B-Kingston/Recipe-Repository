package com.reciperepository.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * One background AI job whose state the Add-recipe screen observes. The row
 * holds its prompt and source draft, so a worker resuming after process death
 * reruns it from the beginning; a row still pending at startup is failed only
 * when WorkManager no longer holds work for it, and workers wait for that
 * reconciliation before running.
 */
@Entity(tableName = "ai_jobs")
data class AiJobEntity(
    @PrimaryKey val id: String,
    val kind: String,
    /** pending, done, failed, or needs_settings. */
    val status: String,
    /** The Add-recipe prompt, or an alteration's instruction. */
    val prompt: String,
    /** The draft an alteration changes; null for a generation. */
    @ColumnInfo(name = "source_draft_id") val sourceDraftId: String?,
    @ColumnInfo(name = "draft_id") val draftId: String?,
    val error: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
)

@Dao
interface AiJobDao {

    @Insert
    suspend fun insert(job: AiJobEntity)

    @Query("SELECT * FROM ai_jobs WHERE id = :id")
    suspend fun find(id: String): AiJobEntity?

    @Query("SELECT * FROM ai_jobs WHERE id = :id")
    fun observe(id: String): Flow<AiJobEntity?>

    /** What the library may still show: running work, and finished work from the draft's day. */
    @Query("SELECT * FROM ai_jobs WHERE status = 'pending' OR created_at >= :since ORDER BY created_at DESC")
    fun observeSince(since: String): Flow<List<AiJobEntity>>

    @Query("SELECT * FROM ai_jobs WHERE draft_id = :draftId")
    suspend fun findByDraft(draftId: String): List<AiJobEntity>

    @Query("SELECT * FROM ai_jobs WHERE status = 'pending'")
    suspend fun pending(): List<AiJobEntity>

    /** Records an outcome once; a job another run already finished stays as it is. */
    @Query(
        """UPDATE ai_jobs SET status = :status, draft_id = :draftId, error = :error
           WHERE id = :id AND status = 'pending'""",
    )
    suspend fun finish(id: String, status: String, draftId: String?, error: String)

    @Query("UPDATE ai_jobs SET status = 'failed', error = :error WHERE id = :id AND status = 'pending'")
    suspend fun fail(id: String, error: String)
}
