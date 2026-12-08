package com.reciperepository.app.data.repo

import androidx.room.withTransaction
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.BlockEntity
import com.reciperepository.app.data.db.ChangeState
import com.reciperepository.app.data.db.ChatMessageEntity
import com.reciperepository.app.data.db.ChatRole
import com.reciperepository.app.data.db.ChatStatus
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.ChatProposal
import com.reciperepository.app.domain.RecipeSnapshot
import com.reciperepository.app.domain.Section
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.charCount
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.domain.trimUnicode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/** The most characters a chat question may have. */
const val MAX_QUESTION_CHARS: Int = 1000

/** One row of the recipe chat. */
data class ChatMessage(
    val id: String,
    val role: ChatRole,
    val content: String,
    val status: ChatStatus,
    val changeLabel: String,
    val changeState: ChangeState,
    /** The proposal while it awaits the cook, else null. */
    val proposal: ChatProposal?,
    val proposalBase: String,
    val sources: List<Source>,
    val createdAt: String,
) {
    val time: String get() = displayTimestamp(createdAt)
}

/** What a finished answer did about changing the recipe. */
sealed class AnswerProposal {

    /** It proposed no change. */
    data object None : AnswerProposal()

    /** It proposed one that failed validation; the drawer says so. */
    data object Refused : AnswerProposal()

    /** It proposes one awaiting Accept or Deny. */
    class Ready(
        val label: String,
        val proposal: ChatProposal,
        /** The recipe's updated_at when the chat read it. */
        val base: String,
    ) : AnswerProposal()
}

/**
 * One recipe's private conversation and its proposals. Ports the persistence
 * half of src/recipes.rs and src/chat.rs: one answer runs at a time, a
 * proposal applies in one transaction or refuses when the recipe moved, and
 * every applied change leaves a divider and a version.
 */
class ChatRepository(
    private val db: AppDatabase,
    private val recipes: RecipeRepository,
) {
    private val chats = db.chatDao()
    private val notes = db.noteDao()
    private val recipeDao = db.recipeDao()
    private val blockDao = db.blockDao()

    fun observeThread(recipeId: String): Flow<List<ChatMessage>> =
        chats.observeThread(recipeId)
            .map { rows -> rows.map { it.toChatMessage() } }
            .flowOn(Dispatchers.Default)

    suspend fun thread(recipeId: String): List<ChatMessage> =
        chats.thread(recipeId).map { it.toChatMessage() }

    /**
     * Stores a question with its pending answer; null while another answer in
     * the thread is still running, so the thread stays in order.
     */
    suspend fun startTurn(recipeId: String, question: String): String? {
        val text = question.trimUnicode()
        if (text.isEmpty()) throw DataError.Invalid("Question is required.")
        if (text.charCount() > MAX_QUESTION_CHARS) {
            throw DataError.Invalid("Keep the question under $MAX_QUESTION_CHARS characters.")
        }
        recipes.requireRecipe(recipeId)
        return db.withTransaction {
            if (chats.hasPending(recipeId)) return@withTransaction null
            val answer = newId()
            val now = stamp()
            chats.insert(
                ChatMessageEntity(
                    id = newId(),
                    recipeId = recipeId,
                    role = ChatRole.User,
                    content = text,
                    status = ChatStatus.Done,
                    changeLabel = "",
                    changeState = ChangeState.None,
                    proposalJson = "",
                    proposalBase = "",
                    sourcesJson = "",
                    createdAt = now,
                ),
            )
            chats.insert(
                ChatMessageEntity(
                    id = answer,
                    recipeId = recipeId,
                    role = ChatRole.Assistant,
                    content = "",
                    status = ChatStatus.Pending,
                    changeLabel = "",
                    changeState = ChangeState.None,
                    proposalJson = "",
                    proposalBase = "",
                    sourcesJson = "",
                    createdAt = now,
                ),
            )
            answer
        }
    }

    /**
     * Fills in a pending answer, with the already-encoded source list and what
     * it did about a change.
     */
    suspend fun finishAnswer(
        recipeId: String,
        answerId: String,
        reply: String,
        sourcesJson: String,
        proposal: AnswerProposal,
    ) {
        val ready = proposal as? AnswerProposal.Ready
        chats.finishAnswer(
            recipeId = recipeId,
            answerId = answerId,
            content = reply,
            sourcesJson = sourcesJson,
            changeLabel = ready?.label.orEmpty(),
            changeState = when (proposal) {
                AnswerProposal.None -> ChangeState.None
                AnswerProposal.Refused -> ChangeState.Failed
                is AnswerProposal.Ready -> ChangeState.Ready
            },
            proposalJson = ready?.let { AppJson.encodeToString(it.proposal) }.orEmpty(),
            proposalBase = ready?.base.orEmpty(),
        )
    }

    /** Marks a pending answer as failed with the text to show in its place. */
    suspend fun failAnswer(
        recipeId: String,
        answerId: String,
        message: String,
        needsSettings: Boolean = false,
    ) {
        chats.failAnswer(
            recipeId = recipeId,
            answerId = answerId,
            content = message,
            status = if (needsSettings) ChatStatus.NeedsSettings else ChatStatus.Failed,
        )
    }

    /** Deletes the whole conversation about a recipe. */
    suspend fun clear(recipeId: String) {
        chats.clear(recipeId)
    }

    /** Answers running when the app stopped can never finish; call at startup. */
    suspend fun failInterrupted() {
        chats.failInterrupted()
    }

    /** Denies a proposal; false when there was none awaiting the cook. */
    suspend fun declineProposal(recipeId: String, answerId: String): Boolean =
        chats.decline(answerId, recipeId) > 0

    /**
     * Applies an accepted proposal in one transaction. A kept item keeps its
     * row (and its step moment); removed items go and new ones are inserted.
     * [dividerLabel] names the change (the model's label, else a summary the
     * domain builds) because the persisted divider and version carry it.
     * Throws [DataError.Stale] when the recipe changed after the chat read it,
     * and returns false when the proposal was already decided or cleared.
     */
    suspend fun acceptProposal(
        recipeId: String,
        answerId: String,
        dividerLabel: (modelLabel: String, before: RecipeSnapshot, after: RecipeSnapshot) -> String,
    ): Boolean {
        var applied = false
        db.withTransaction {
            val row = chats.readyProposal(recipeId, answerId) ?: return@withTransaction
            val proposal = runCatching {
                AppJson.decodeFromString<ChatProposal>(row.proposalJson)
            }.getOrElse { throw DataError.Invalid("Could not read a chat proposal: ${it.message}") }
            val recipe = recipeDao.find(recipeId) ?: throw DataError.NotFound
            val allBlocks = blockDao.blocks(recipeId)
            val ingredients = allBlocks.filter { it.section == Section.Ingredient }
            val steps = allBlocks.filter { it.section == Section.Step }
            if (recipe.updatedAt != row.proposalBase ||
                ingredients.size != proposal.before.ingredients.size ||
                steps.size != proposal.before.steps.size
            ) {
                throw DataError.Stale
            }
            recipes.ensureHistory(recipeId)
            // The chat never names the plate: a new title clears the old name.
            val title = proposal.after.title.trimUnicode()
            val plateName = if (title == recipe.title) recipe.plateName else ""
            recipeDao.updateDetails(
                id = recipeId,
                title = title,
                plateName = plateName,
                description = proposal.after.description.trimUnicode(),
                servings = proposal.after.servings,
                prepMinutes = proposal.after.prepMinutes,
                cookMinutes = proposal.after.cookMinutes,
                updatedAt = stamp(),
            )
            val keptIngredients = proposal.after.ingredients.mapNotNull { it.from }.toSet()
            ingredients.forEachIndexed { index, block ->
                if (index !in keptIngredients) blockDao.delete(block.id)
            }
            blockDao.parkSection(recipeId, Section.Ingredient)
            val placedIngredients = mutableSetOf<Int>()
            proposal.after.ingredients.forEachIndexed { position, item ->
                val existing = item.from
                    ?.takeIf { placedIngredients.add(it) }
                    ?.let { ingredients.getOrNull(it) }
                if (existing != null) {
                    blockDao.updateFields(
                        blockId = existing.id,
                        text = item.name.trimUnicode(),
                        quantity = item.quantity.trimUnicode(),
                        unit = item.unit.trimUnicode(),
                        optional = item.optional,
                    )
                    blockDao.setPosition(existing.id, position.toLong())
                } else {
                    blockDao.insert(
                        BlockEntity(
                            id = newId(),
                            recipeId = recipeId,
                            section = Section.Ingredient,
                            position = position.toLong(),
                            text = item.name.trimUnicode(),
                            quantity = item.quantity.trimUnicode(),
                            unit = item.unit.trimUnicode(),
                            optional = item.optional,
                        ),
                    )
                }
            }
            val keptSteps = proposal.after.steps.mapNotNull { it.from }.toSet()
            steps.forEachIndexed { index, block ->
                if (index !in keptSteps) blockDao.delete(block.id)
            }
            blockDao.parkSection(recipeId, Section.Step)
            val placedSteps = mutableSetOf<Int>()
            proposal.after.steps.forEachIndexed { position, item ->
                val existing = item.from
                    ?.takeIf { placedSteps.add(it) }
                    ?.let { steps.getOrNull(it) }
                val stepId = if (existing != null) {
                    blockDao.updateStepText(existing.id, position.toLong(), item.text.trimUnicode())
                    existing.id
                } else {
                    newId().also { id ->
                        blockDao.insert(
                            BlockEntity(
                                id = id,
                                recipeId = recipeId,
                                section = Section.Step,
                                position = position.toLong(),
                                text = item.text.trimUnicode(),
                                quantity = "",
                                unit = "",
                                optional = false,
                            ),
                        )
                    }
                }
                recipes.replaceStepUses(stepId, item.ingredients)
            }
            val proposed = proposal.after.snapshot()
            if (proposal.before.ingredients != proposed.ingredients ||
                proposal.before.steps != proposed.steps
            ) {
                recipeDao.invalidateChart(recipeId)
            }
            val saved = recipes.snapshotInTransaction(recipeId)
            val label = dividerLabel(row.changeLabel, proposal.before, saved)
            chats.insert(
                ChatMessageEntity(
                    id = newId(),
                    recipeId = recipeId,
                    role = ChatRole.Change,
                    content = label,
                    status = ChatStatus.Done,
                    changeLabel = "",
                    changeState = ChangeState.None,
                    proposalJson = "",
                    proposalBase = "",
                    sourcesJson = "",
                    createdAt = stamp(),
                ),
            )
            chats.markApplied(answerId, recipeId)
            recipes.recordVersion(recipeId, "Chat: $label")
            applied = true
        }
        return applied
    }

    /** The chat answers in this thread that were kept as notes. */
    suspend fun keptAnswers(recipeId: String): Set<String> =
        notes.keptChatAnswers(recipeId).toSet()

    /** A finished answer's text, if it is on this recipe. */
    suspend fun answerText(recipeId: String, answerId: String): String? =
        chats.answerText(recipeId, answerId)

    /** The version matching the recipe now. */
    suspend fun currentVersion(recipeId: String): Long = recipes.currentVersion(recipeId)

    private fun ChatMessageEntity.toChatMessage(): ChatMessage {
        val proposal = if (changeState == ChangeState.Ready && proposalJson.isNotEmpty()) {
            runCatching { AppJson.decodeFromString<ChatProposal>(proposalJson) }.getOrNull()
        } else {
            null
        }
        val decodedSources = if (sourcesJson.isEmpty()) {
            emptyList()
        } else {
            runCatching { AppJson.decodeFromString<List<Source>>(sourcesJson) }.getOrDefault(emptyList())
        }
        return ChatMessage(
            id = id,
            role = role,
            content = content,
            status = status,
            changeLabel = changeLabel,
            changeState = changeState,
            proposal = proposal,
            proposalBase = proposalBase,
            sources = decodedSources,
            createdAt = createdAt,
        )
    }

}
