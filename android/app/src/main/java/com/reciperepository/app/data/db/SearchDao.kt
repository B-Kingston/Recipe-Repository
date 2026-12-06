package com.reciperepository.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface SearchDao {

    @Insert
    suspend fun insert(index: RecipeSearchEntity)

    @Query("DELETE FROM recipe_search WHERE recipe_id = :recipeId")
    suspend fun delete(recipeId: String)

    @Query("SELECT * FROM recipe_search WHERE recipe_id = :recipeId")
    suspend fun find(recipeId: String): RecipeSearchEntity?

    /**
     * FTS4 hits for a MATCH expression, with the `pcnalx` matchinfo blob the
     * search package turns into BM25 scores: phrase count, column count,
     * document hit counts, average row length, and per-row length and hits.
     * Column order follows [RecipeSearchEntity].
     */
    @Query(
        """SELECT recipe_id AS recipeId, matchinfo(recipe_search, 'pcnalx') AS matchinfo
           FROM recipe_search WHERE recipe_search MATCH :matchQuery""",
    )
    suspend fun search(matchQuery: String): List<SearchHit>
}

data class SearchHit(val recipeId: String, val matchinfo: ByteArray)
