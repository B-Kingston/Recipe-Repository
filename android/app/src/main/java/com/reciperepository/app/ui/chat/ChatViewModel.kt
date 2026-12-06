package com.reciperepository.app.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.ai.flow.AcceptOutcome
import com.reciperepository.app.ai.flow.RecipeChat
import com.reciperepository.app.data.db.ChangeState
import com.reciperepository.app.data.db.ChatStatus
import com.reciperepository.app.data.repo.ChatMessage
import com.reciperepository.app.data.repo.ChatRepository
import com.reciperepository.app.data.repo.MAX_QUESTION_CHARS
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.domain.charCount
import com.reciperepository.app.domain.trimUnicode
import com.reciperepository.app.ui.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * A one-line status above the thread, in the server's wording (src/chat.rs
 * `panel`). A [Failure] carries the mapped [userMessage] of a refused action.
 */
sealed interface ChatNotice {
    data object Busy : ChatNotice
    data object Cleared : ChatNotice
    data object Kept : ChatNotice
    data object ChangeApplied : ChatNotice
    data object ChangeDeclined : ChatNotice
    data object ChangeStale : ChatNotice
    data class Failure(val message: String) : ChatNotice
}

/** Everything the chat panel shows. */
data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val keptAnswerIds: Set<String> = emptySet(),
    /** Answers whose proposal was made against an older recipe, so Accept would refuse. */
    val staleAnswerIds: Set<String> = emptySet(),
    val question: String = "",
    val pending: Boolean = false,
    val notice: ChatNotice? = null,
    val confirmingClear: Boolean = false,
    val enabled: Boolean = true,
) {
    /** Whether the cook can send [question] now. */
    val canAsk: Boolean
        get() = enabled && !pending && question.trimUnicode().isNotEmpty()
}

/**
 * The recipe chat's state: one private thread per recipe, the composer, the
 * kept answers, and the outcome of the last action (src/chat.rs). Answers run
 * in the app scope and are persisted, so closing the sheet never loses one.
 */
class ChatViewModel(
    private val recipeId: String,
    private val recipeChat: RecipeChat,
    private val chats: ChatRepository,
    recipes: RecipeRepository,
    settings: SettingsRepository,
) : ViewModel() {

    private data class Local(
        val question: String = "",
        val notice: ChatNotice? = null,
        val confirmingClear: Boolean = false,
        val enabled: Boolean = true,
    )

    private val local = MutableStateFlow(Local())
    private val kept = MutableStateFlow<Set<String>>(emptySet())

    val state: StateFlow<ChatUiState> = combine(
        chats.observeThread(recipeId),
        recipes.observeRecipe(recipeId).map { it?.updatedAt.orEmpty() },
        kept,
        local,
    ) { messages, recipeUpdatedAt, keptAnswers, current ->
        ChatUiState(
            messages = messages,
            keptAnswerIds = keptAnswers,
            staleAnswerIds = staleAnswers(messages, recipeUpdatedAt),
            question = current.question,
            pending = messages.any { it.status == ChatStatus.Pending },
            notice = current.notice,
            confirmingClear = current.confirmingClear,
            enabled = current.enabled,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatUiState())

    init {
        viewModelScope.launch {
            local.update { it.copy(enabled = settings.recipeChatEnabled()) }
            kept.value = chats.keptAnswers(recipeId)
        }
    }

    fun setQuestion(raw: String) {
        local.update { it.copy(question = capQuestion(raw)) }
    }

    fun ask(question: String) {
        if (question.trimUnicode().isEmpty()) return
        action {
            local.update { it.copy(notice = null) }
            // Null means another answer in this thread is still running.
            if (recipeChat.ask(recipeId, question) == null) {
                local.update { it.copy(notice = ChatNotice.Busy) }
            } else {
                local.update { it.copy(question = "") }
            }
        }
    }

    fun accept(answerId: String) {
        action {
            local.update { it.copy(notice = null) }
            val notice = when (recipeChat.accept(recipeId, answerId)) {
                AcceptOutcome.Applied -> ChatNotice.ChangeApplied
                AcceptOutcome.Stale -> ChatNotice.ChangeStale
                AcceptOutcome.Gone -> null
            }
            local.update { it.copy(notice = notice) }
        }
    }

    fun decline(answerId: String) {
        action {
            local.update { it.copy(notice = null) }
            if (recipeChat.decline(recipeId, answerId)) {
                local.update { it.copy(notice = ChatNotice.ChangeDeclined) }
            }
        }
    }

    fun keepAsNote(answerId: String) {
        action {
            local.update { it.copy(notice = null) }
            recipeChat.keepAsNote(recipeId, answerId)
            kept.value = chats.keptAnswers(recipeId)
            local.update { it.copy(notice = ChatNotice.Kept) }
        }
    }

    fun requestClear() {
        local.update { it.copy(confirmingClear = true) }
    }

    fun dismissClear() {
        local.update { it.copy(confirmingClear = false) }
    }

    fun clear() {
        action {
            local.update { it.copy(confirmingClear = false, notice = null) }
            recipeChat.clear(recipeId)
            local.update { it.copy(notice = ChatNotice.Cleared) }
        }
    }

    fun dismissNotice() {
        local.update { it.copy(notice = null) }
    }

    private fun action(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                local.update { it.copy(notice = ChatNotice.Failure(e.userMessage())) }
            }
        }
    }
}

/** The ask field stops at the server's 1000-character question limit while typing. */
private fun capQuestion(raw: String): String =
    if (raw.charCount() <= MAX_QUESTION_CHARS) {
        raw
    } else {
        raw.substring(0, raw.offsetByCodePoints(0, MAX_QUESTION_CHARS))
    }

/** A proposal is stale when it was made from a recipe that has since moved. */
private fun staleAnswers(messages: List<ChatMessage>, recipeUpdatedAt: String): Set<String> {
    if (recipeUpdatedAt.isEmpty()) return emptySet()
    return messages
        .filter {
            it.changeState == ChangeState.Ready &&
                it.proposalBase.isNotEmpty() &&
                it.proposalBase != recipeUpdatedAt
        }
        .mapTo(HashSet()) { it.id }
}
