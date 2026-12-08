package com.reciperepository.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {

    @Insert
    suspend fun insert(message: ChatMessageEntity)

    @Query("SELECT * FROM recipe_chat_messages WHERE recipe_id = :recipeId ORDER BY rowid")
    suspend fun thread(recipeId: String): List<ChatMessageEntity>

    @Query("SELECT * FROM recipe_chat_messages WHERE recipe_id = :recipeId ORDER BY rowid")
    fun observeThread(recipeId: String): Flow<List<ChatMessageEntity>>

    /**
     * The settled rows of every recipe, or just [recipeId], grouped by recipe and in
     * conversation order; answers still pending are left out.
     */
    @Query(
        """SELECT * FROM recipe_chat_messages
           WHERE status <> 'pending' AND (:recipeId IS NULL OR recipe_id = :recipeId)
           ORDER BY recipe_id, rowid""",
    )
    suspend fun forExport(recipeId: String?): List<ChatMessageEntity>

    @Query(
        """SELECT EXISTS(SELECT 1 FROM recipe_chat_messages
           WHERE recipe_id = :recipeId AND status = 'pending')""",
    )
    suspend fun hasPending(recipeId: String): Boolean

    @Query(
        """UPDATE recipe_chat_messages SET content = :content, status = 'done',
           sources_json = :sourcesJson, change_label = :changeLabel,
           change_state = :changeState, proposal_json = :proposalJson,
           proposal_base = :proposalBase
           WHERE id = :answerId AND recipe_id = :recipeId AND status = 'pending'""",
    )
    suspend fun finishAnswer(
        recipeId: String,
        answerId: String,
        content: String,
        sourcesJson: String,
        changeLabel: String,
        changeState: ChangeState,
        proposalJson: String,
        proposalBase: String,
    )

    @Query(
        """UPDATE recipe_chat_messages SET content = :content, status = :status
           WHERE id = :answerId AND recipe_id = :recipeId AND status = 'pending'""",
    )
    suspend fun failAnswer(recipeId: String, answerId: String, content: String, status: ChatStatus)

    @Query(
        """UPDATE recipe_chat_messages SET status = 'failed',
           content = 'The answer was interrupted. Ask again.' WHERE status = 'pending'""",
    )
    suspend fun failInterrupted()

    @Query("DELETE FROM recipe_chat_messages WHERE recipe_id = :recipeId")
    suspend fun clear(recipeId: String): Int

    @Query(
        """UPDATE recipe_chat_messages SET change_state = 'discarded'
           WHERE id = :answerId AND recipe_id = :recipeId AND change_state = 'ready'""",
    )
    suspend fun decline(answerId: String, recipeId: String): Int

    @Query(
        """SELECT change_label AS changeLabel, proposal_json AS proposalJson,
           proposal_base AS proposalBase FROM recipe_chat_messages
           WHERE id = :answerId AND recipe_id = :recipeId AND role = 'assistant'
             AND change_state = 'ready' AND proposal_json <> ''""",
    )
    suspend fun readyProposal(recipeId: String, answerId: String): ReadyProposalRow?

    @Query(
        """UPDATE recipe_chat_messages SET change_state = 'applied'
           WHERE id = :answerId AND recipe_id = :recipeId""",
    )
    suspend fun markApplied(answerId: String, recipeId: String)

    @Query(
        """SELECT content FROM recipe_chat_messages
           WHERE id = :answerId AND recipe_id = :recipeId
             AND role = 'assistant' AND status = 'done'""",
    )
    suspend fun answerText(recipeId: String, answerId: String): String?
}

data class ReadyProposalRow(
    val changeLabel: String,
    val proposalJson: String,
    val proposalBase: String,
)
