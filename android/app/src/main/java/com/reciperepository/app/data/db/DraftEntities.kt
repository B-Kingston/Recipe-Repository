package com.reciperepository.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "ai_drafts", indices = [Index(value = ["expires_at"])])
data class DraftEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "recipe_json") val recipeJson: String,
    @ColumnInfo(name = "sources_json") val sourcesJson: String,
    @ColumnInfo(name = "evidence_json", defaultValue = "''") val evidenceJson: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "expires_at") val expiresAt: String,
)

// No foreign key to ai_drafts, as on the server: pruning and consuming a draft
// remove these rows explicitly.
@Entity(tableName = "draft_thumbnails", primaryKeys = ["draft_id", "idx"])
data class DraftThumbnailEntity(
    @ColumnInfo(name = "draft_id") val draftId: String,
    val idx: Int,
    val seconds: Long,
    @ColumnInfo(name = "image_path") val imagePath: String,
)
