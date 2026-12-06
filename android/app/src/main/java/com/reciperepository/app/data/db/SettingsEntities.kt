package com.reciperepository.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "app_settings")
data class SettingEntity(
    @PrimaryKey val key: String,
    val value: String,
    @ColumnInfo(name = "updated_at") val updatedAt: String,
)

/**
 * A registered AI endpoint (OpenAI-spec, Anthropic-spec, or a compatible
 * server). Its API key lives in SecretStore under [id], never here.
 */
@Entity(tableName = "ai_endpoints")
data class EndpointEntity(
    @PrimaryKey val id: String,
    val name: String,
    val spec: String,
    @ColumnInfo(name = "base_url") val baseUrl: String,
    @ColumnInfo(defaultValue = "''") val model: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "updated_at") val updatedAt: String,
    @ColumnInfo(name = "auth_failed_at") val authFailedAt: String?,
)

/** Whether a subscription login last worked; replaces the old credential rows' metadata. */
@Entity(tableName = "login_health")
data class LoginHealthEntity(
    @PrimaryKey val provider: String,
    @ColumnInfo(name = "updated_at") val updatedAt: String,
    @ColumnInfo(name = "auth_failed_at") val authFailedAt: String?,
)
