package com.reciperepository.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** The per-replica local change counter (always row id 1). */
@Entity(tableName = "sync_counter")
data class SyncCounterEntity(
    @PrimaryKey val id: Int = 1,
    val seq: Long,
)

/**
 * One row per synced document. Triggers keep it current; [deleted] is a
 * tombstone that survives the cascade that removed its table row.
 */
@Entity(
    tableName = "sync_docs",
    indices = [Index(value = ["seq"], name = "sync_docs_feed")],
)
data class SyncDocEntity(
    @PrimaryKey @ColumnInfo(name = "doc_id") val docId: String,
    val kind: String,
    @ColumnInfo(name = "recipe_id") val recipeId: String,
    val seq: Long,
    @ColumnInfo(defaultValue = "0") val deleted: Boolean,
)

/** The one hub this replica is linked to, or no row when sync is off. */
@Entity(tableName = "link_state")
data class LinkStateEntity(
    @PrimaryKey val id: Int = 1,
    /** "server" or "cloud". */
    val hub: String,
    @ColumnInfo(name = "hub_url") val hubUrl: String,
    @ColumnInfo(name = "last_rev") val lastRev: Long,
    @ColumnInfo(name = "last_synced_at") val lastSyncedAt: String?,
    @ColumnInfo(name = "last_error") val lastError: String?,
    @ColumnInfo(name = "conflict_count") val conflictCount: Int,
    /** Last known GET /v1/account facts, for the offline stop 2 guard. */
    val devices: Int?,
    @ColumnInfo(name = "has_passphrase") val hasPassphrase: Boolean?,
    val notice: String?,
)

/** Per-document sync tracking: the hub rev we last saw and the local seq it applied. */
@Entity(tableName = "link_docs")
data class LinkDocEntity(
    @PrimaryKey @ColumnInfo(name = "doc_id") val docId: String,
    @ColumnInfo(name = "hub_rev") val hubRev: Long,
    @ColumnInfo(name = "applied_seq") val appliedSeq: Long,
)
