package com.reciperepository.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** A row of the recipe chat: a question, an answer, or a change divider. */
@Entity(
    tableName = "recipe_chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = RecipeEntity::class,
            parentColumns = ["id"],
            childColumns = ["recipe_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["recipe_id"])],
)
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "recipe_id") val recipeId: String,
    val role: ChatRole,
    @ColumnInfo(defaultValue = "''") val content: String,
    @ColumnInfo(defaultValue = "'done'") val status: ChatStatus,
    @ColumnInfo(name = "change_label", defaultValue = "''") val changeLabel: String,
    @ColumnInfo(name = "change_state", defaultValue = "''") val changeState: ChangeState,
    @ColumnInfo(name = "proposal_json", defaultValue = "''") val proposalJson: String,
    @ColumnInfo(name = "proposal_base", defaultValue = "''") val proposalBase: String,
    @ColumnInfo(name = "sources_json", defaultValue = "''") val sourcesJson: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
)

enum class ChatRole(val db: String) {
    User("user"),
    Assistant("assistant"),
    Change("change"),
}

enum class ChatStatus(val db: String) {
    Pending("pending"),
    Done("done"),
    Failed("failed"),
    NeedsSettings("needs_settings"),
}

/** What a finished answer did about changing the recipe. */
enum class ChangeState(val db: String) {
    None(""),
    Drafting("drafting"),
    Ready("ready"),
    Applied("applied"),
    Discarded("discarded"),
    Failed("failed"),
}
