package com.reciperepository.app.data.db

import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SettingsDao {

    @Query("SELECT value FROM app_settings WHERE key = :key")
    suspend fun value(key: String): String?

    @Query("SELECT * FROM app_settings WHERE key = :key")
    fun observe(key: String): Flow<SettingEntity?>

    @Query(
        """INSERT INTO app_settings(key, value, updated_at) VALUES (:key, :value, :updatedAt)
           ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at""",
    )
    suspend fun set(key: String, value: String, updatedAt: String)

    @Query("DELETE FROM app_settings WHERE key = :key")
    suspend fun remove(key: String)
}
