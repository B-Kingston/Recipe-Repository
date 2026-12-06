package com.reciperepository.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** The AI endpoint registry. Keys are kept in SecretStore under each endpoint id. */
@Dao
interface EndpointDao {

    @Query("SELECT * FROM ai_endpoints ORDER BY created_at")
    suspend fun all(): List<EndpointEntity>

    @Query("SELECT * FROM ai_endpoints ORDER BY created_at")
    fun observeAll(): Flow<List<EndpointEntity>>

    @Query("SELECT * FROM ai_endpoints WHERE id = :id")
    suspend fun find(id: String): EndpointEntity?

    @Insert
    suspend fun insert(endpoint: EndpointEntity)

    @Query("UPDATE ai_endpoints SET model = :model, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateModel(id: String, model: String, updatedAt: String)

    @Query("DELETE FROM ai_endpoints WHERE id = :id")
    suspend fun delete(id: String)

    /** Stamps or clears a refused key; a clear is a no-op when none is recorded. */
    @Query(
        """UPDATE ai_endpoints SET auth_failed_at = :failedAt
           WHERE id = :id AND (:failedAt IS NOT NULL OR auth_failed_at IS NOT NULL)""",
    )
    suspend fun markAuthFailed(id: String, failedAt: String?)
}

@Dao
interface LoginHealthDao {

    @Query("SELECT * FROM login_health WHERE provider = :provider")
    suspend fun find(provider: String): LoginHealthEntity?

    @Query("SELECT * FROM login_health WHERE provider = :provider")
    fun observe(provider: String): Flow<LoginHealthEntity?>

    @Query(
        """INSERT INTO login_health(provider, updated_at, auth_failed_at)
           VALUES (:provider, :updatedAt, :failedAt)
           ON CONFLICT(provider) DO UPDATE SET
             updated_at = excluded.updated_at, auth_failed_at = excluded.auth_failed_at""",
    )
    suspend fun record(provider: String, updatedAt: String, failedAt: String?)

    /** Clears a refusal and stamps the success; a no-op when no flag was set. */
    @Query(
        """UPDATE login_health SET auth_failed_at = NULL, updated_at = :at
           WHERE provider = :provider AND auth_failed_at IS NOT NULL""",
    )
    suspend fun clearFailure(provider: String, at: String)
}
