package com.reciperepository.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * One video import whose state the import page observes (the server's
 * `MediaDebugRun` plus its import page). The row holds the URL, notes and
 * options, so a worker resuming after process death or a retry has everything
 * it needs; channel states and technical details are the page's live snapshot.
 * Free-text JSON columns are encoded by the importer, not Room.
 */
@Entity(tableName = "import_runs", indices = [Index(value = ["created_at"])])
data class ImportRunEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "source_url") val sourceUrl: String,
    val notes: String,
    /** The ticked channels, as the importer's ImportOptions JSON. */
    val options: String,
    /** extract, clean or generate. */
    val stage: String,
    /** running, failed or done. */
    val status: String,
    @ColumnInfo(name = "caption_state") val captionState: String,
    @ColumnInfo(name = "caption_detail") val captionDetail: String,
    @ColumnInfo(name = "speech_state") val speechState: String,
    @ColumnInfo(name = "speech_detail") val speechDetail: String,
    @ColumnInfo(name = "ocr_state") val ocrState: String,
    @ColumnInfo(name = "ocr_detail") val ocrDetail: String,
    @ColumnInfo(name = "error_message") val errorMessage: String,
    /** The failure is fixed in Settings (a missing or refused AI login). */
    @ColumnInfo(name = "error_settings") val errorSettings: Boolean,
    val warnings: String,
    val details: String,
    @ColumnInfo(name = "draft_id") val draftId: String?,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "updated_at") val updatedAt: String,
)

@Dao
interface ImportRunDao {

    @Insert
    suspend fun insert(run: ImportRunEntity)

    @Query("SELECT * FROM import_runs WHERE id = :id")
    suspend fun find(id: String): ImportRunEntity?

    @Query("SELECT * FROM import_runs WHERE id = :id")
    fun observe(id: String): Flow<ImportRunEntity?>

    /** What the library may still show: running work, and finished work from the draft's day. */
    @Query("SELECT * FROM import_runs WHERE status = 'running' OR created_at >= :since ORDER BY created_at DESC")
    fun observeSince(since: String): Flow<List<ImportRunEntity>>

    @Query("SELECT * FROM import_runs WHERE draft_id = :draftId")
    suspend fun findByDraft(draftId: String): List<ImportRunEntity>

    @Update
    suspend fun update(run: ImportRunEntity)

    /** Runs a process death left running; startup fails them. */
    @Query("SELECT * FROM import_runs WHERE status = 'running'")
    suspend fun running(): List<ImportRunEntity>

    /** Runs live as long as a draft: a day. */
    @Query("DELETE FROM import_runs WHERE created_at < :cutoff")
    suspend fun deleteOlderThan(cutoff: String)
}
