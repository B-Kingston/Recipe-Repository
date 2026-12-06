package com.reciperepository.app.ai.flow

import com.reciperepository.app.ai.ProviderPresets
import com.reciperepository.app.ai.search.WebSearch
import com.reciperepository.app.ai.search.WebSearchConfig
import com.reciperepository.app.data.db.ChangeState
import com.reciperepository.app.data.db.ChatRole
import com.reciperepository.app.data.db.ChatStatus
import com.reciperepository.app.data.repo.AnswerProposal
import com.reciperepository.app.data.repo.ChatMessage
import com.reciperepository.app.data.repo.ChatNote
import com.reciperepository.app.data.repo.ChatRepository
import com.reciperepository.app.data.repo.DataError
import com.reciperepository.app.data.repo.toAppError
import com.reciperepository.app.data.repo.MAX_NOTE_CHARS
import com.reciperepository.app.data.repo.NoteRepository
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.repo.VersionSummary
import com.reciperepository.app.data.repo.displayTimestamp
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.CHAT_SYSTEM_PROMPT
import com.reciperepository.app.domain.ChatProposal
import com.reciperepository.app.domain.clip
import com.reciperepository.app.domain.dividerLabel
import com.reciperepository.app.domain.measurementRule
import com.reciperepository.app.domain.modelLabel
import com.reciperepository.app.domain.recipeDraft
import com.reciperepository.app.domain.sourcesJson
import com.reciperepository.app.domain.trimUnicode
import com.reciperepository.app.domain.validProposal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString

/** The most characters an answer keeps. */
private const val MAX_REPLY_CHARS = 6_000

/** Earlier rows sent with each question; the recipe itself always goes whole. */
private const val HISTORY_ROWS = 16

private const val MAX_HISTORY_ROW_CHARS = 1_500

/** What the chat's tools can read. */
private const val CHAT_NOTES = 40
private const val MAX_CHAT_NOTE_CHARS = 2_000
private const val CHAT_VERSIONS = 12

/** The app_settings key naming the search provider whose key is in SecretStore. */
const val WEB_SEARCH_PROVIDER_SETTING: String = "web_search_provider"

/** What happened when the cook accepted a proposal. */
sealed interface AcceptOutcome {
    data object Applied : AcceptOutcome

    /** The recipe changed after the chat read it, so nothing was saved. */
    data object Stale : AcceptOutcome

    /** There was no proposal awaiting the cook. */
    data object Gone : AcceptOutcome
}

/**
 * The recipe chat flow: starts a turn, answers it in the app scope through the
 * tool loop, and applies what the cook accepts (src/chat.rs). Answers are
 * persisted as pending, so a process death fails them at startup.
 */
class RecipeChat internal constructor(
    private val scope: CoroutineScope,
    private val backends: AiBackends,
    private val calls: AiCalls,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    private val webSearch: WebSearch,
    private val chats: ChatRepository,
    private val recipes: RecipeRepository,
    private val notes: NoteRepository,
) {

    /**
     * Stores [question] with a pending answer and answers it in the background.
     * Returns the answer's id, or null while another answer in the thread runs.
     */
    suspend fun ask(recipeId: String, question: String): String? {
        requireEnabled()
        val answerId = try {
            chats.startTurn(recipeId, question)
        } catch (e: DataError) {
            throw e.toAppError()
        } ?: return null
        scope.launch {
            try {
                answer(recipeId, answerId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val (needsSettings, message) = failure(e)
                try {
                    chats.failAnswer(recipeId, answerId, message, needsSettings)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A thread cleared meanwhile has no row left to fail.
                }
            }
        }
        return answerId
    }

    private suspend fun answer(recipeId: String, answerId: String) {
        val thread = chats.thread(recipeId)
        val snapshot = recipes.recipeSnapshot(recipeId)
        val base = recipes.recipe(recipeId).updatedAt
        val notes = notes.chatNotes(recipeId, CHAT_NOTES)
        val versions = recipes.versions(recipeId)
        val library = libraryFor(recipeId, notes, versions)
        val prompt = chatPrompt(AppJson.encodeToString(snapshot), librarySummary(notes, versions), thread, answerId)
            ?: return
        val backend = backends.resolve()
        val systemPrompt = chatSystemPrompt()
        val search = searchFor(backend)
        val answer = calls.run(backend) { _ ->
            answerChat(
                complete = { request -> calls.complete(backend, request) },
                systemPrompt = systemPrompt,
                prompt = prompt,
                library = library,
                search = search,
                recipe = recipeDraft(snapshot),
                effort = backend.effort,
            )
        }
        val reply = clip(answer.reply.trimUnicode(), MAX_REPLY_CHARS)
        if (reply.isEmpty()) throw AppError.Ai()
        val sources = sourcesJson(answer.sources)
        val proposal = answer.proposal
        if (proposal != null && !validProposal(snapshot, proposal)) {
            chats.finishAnswer(recipeId, answerId, reply, sources, AnswerProposal.Refused)
            return
        }
        val ready = proposal?.let {
            AnswerProposal.Ready(modelLabel(answer.label), ChatProposal(snapshot, it), base)
        }
        chats.finishAnswer(recipeId, answerId, reply, sources, ready ?: AnswerProposal.None)
    }

    /** The chat's posture: the provider's own search, else the cook's search key, else none. */
    private suspend fun searchFor(backend: Backend): ChatSearch? {
        if (backend.hasWebSearch) return ChatSearch.Hosted { request -> calls.complete(backend, request) }
        val config = webSearchConfig(settings, secrets) ?: return null
        return ChatSearch.Api(config, webSearch)
    }

    private suspend fun chatSystemPrompt(): String {
        val rule = measurementRule(settings.measurementSystem().db) ?: return CHAT_SYSTEM_PROMPT
        return "$CHAT_SYSTEM_PROMPT\n\n$rule Apply this to amounts you add or change; convert existing ones only when asked."
    }

    private suspend fun libraryFor(
        recipeId: String,
        notes: List<ChatNote>,
        versions: List<VersionSummary>,
    ): ChatLibrary {
        val wanted = (versions.take(CHAT_VERSIONS).map { it.version } + notes.mapNotNull { it.version })
            .filter { version -> versions.any { it.version == version } }
            .toSortedSet()
        val saved = wanted.reversed().map { version ->
            val detail = recipes.findVersion(recipeId, version)
            LibraryVersion(detail.version, detail.label, displayTimestamp(detail.createdAt), detail.snapshot)
        }
        return ChatLibrary(
            notes = notes.map {
                LibraryNote(
                    version = it.version,
                    createdAt = displayTimestamp(it.createdAt),
                    text = clip(it.body, MAX_CHAT_NOTE_CHARS),
                    hasPhoto = it.photoPath != null,
                )
            },
            versions = saved,
            currentVersion = versions.firstOrNull()?.version,
        )
    }

    /** Applies an accepted proposal in one transaction; the recipe stays as it is when stale or gone. */
    suspend fun accept(recipeId: String, answerId: String): AcceptOutcome {
        requireEnabled()
        return try {
            if (chats.acceptProposal(recipeId, answerId, ::dividerLabel)) AcceptOutcome.Applied else AcceptOutcome.Gone
        } catch (e: DataError.Stale) {
            AcceptOutcome.Stale
        } catch (e: DataError) {
            throw e.toAppError()
        }
    }

    /** Denies a proposal; false when there was none awaiting the cook. */
    suspend fun decline(recipeId: String, answerId: String): Boolean {
        requireEnabled()
        return try {
            chats.declineProposal(recipeId, answerId)
        } catch (e: DataError) {
            throw e.toAppError()
        }
    }

    suspend fun clear(recipeId: String) {
        requireEnabled()
        chats.clear(recipeId)
    }

    /** Keeps a finished answer as a note on the whole recipe, once. */
    suspend fun keepAsNote(recipeId: String, answerId: String) {
        requireEnabled()
        val text = chats.answerText(recipeId, answerId) ?: throw AppError.NotFound()
        try {
            notes.keepChatAnswer(recipeId, answerId, clip(text, MAX_NOTE_CHARS))
        } catch (e: DataError) {
            throw e.toAppError()
        }
    }

    private suspend fun requireEnabled() {
        if (!settings.recipeChatEnabled()) throw AppError.NotFound()
    }
}

/** The cook's search key when Settings names a provider the app knows. */
internal suspend fun webSearchConfig(settings: SettingsRepository, secrets: SecretStore): WebSearchConfig? {
    val provider = settings.value(WEB_SEARCH_PROVIDER_SETTING)?.trimUnicode().orEmpty()
    if (ProviderPresets.webSearch.none { it.key == provider }) return null
    val key = secrets.webSearchKey(provider)?.trimUnicode().orEmpty()
    return key.takeIf { it.isNotEmpty() }?.let { WebSearchConfig(provider, it) }
}

/** What a failed answer shows, and whether the fix is in Settings. */
private fun failure(error: Exception): Pair<Boolean, String> = when (error) {
    is AppError.AiNotConfigured, is AppError.AiLoginRefused -> true to error.userMessage
    else -> false to "The assistant could not answer just now. Ask again in a moment."
}

// Port of src/chat.rs::chat_prompt
/**
 * The prompt for one answer: the recipe as it is now, what the tools can find,
 * the conversation before the question (dividers included, so the model knows
 * the recipe changed since earlier answers), and the question itself. Null when
 * the answer is no longer in the thread.
 */
internal fun chatPrompt(
    recipeJson: String,
    librarySummary: String,
    thread: List<ChatMessage>,
    answerId: String,
): String? {
    val position = thread.indexOfFirst { it.id == answerId }
    if (position < 0) return null
    val question = thread.take(position).lastOrNull { it.role == ChatRole.User }?.content ?: return null
    val earlier = thread.take((position - 1).coerceAtLeast(0)).mapNotNull { row ->
        when {
            row.role == ChatRole.User -> "Cook: ${clip(row.content, MAX_HISTORY_ROW_CHARS)}"
            row.role == ChatRole.Assistant && row.status == ChatStatus.Done ->
                "Assistant: ${clip(row.content, MAX_HISTORY_ROW_CHARS)}" + when (row.changeState) {
                    ChangeState.Ready ->
                        " [The changes proposed here await the cook's Accept or Deny; they are not in the recipe JSON above.]"

                    ChangeState.Discarded ->
                        " [The cook denied the changes proposed here; they were not saved and are not in the recipe JSON above.]"

                    else -> ""
                }

            row.role == ChatRole.Change ->
                "[The cook saved a change to the recipe here: ${row.content}. The recipe JSON above already includes it.]"

            else -> null
        }
    }.takeLast(HISTORY_ROWS)
    return buildString {
        append("Current recipe JSON:\n").append(recipeJson).append("\n\n").append(librarySummary).append("\n\n")
        if (earlier.isNotEmpty()) {
            append("Conversation so far, oldest first:\n").append(earlier.joinToString("\n")).append("\n\n")
        }
        append("Latest question from the cook:\n").append(question)
    }
}

// Port of src/chat.rs::library_summary
/** One line telling the model what its tools can find. */
internal fun librarySummary(
    notes: List<ChatNote>,
    versions: List<VersionSummary>,
): String {
    val photos = notes.count { it.photoPath != null }
    val count = if (notes.size >= CHAT_NOTES) "${notes.size} or more" else notes.size.toString()
    var line = when {
        notes.isEmpty() -> "The cook has not kept any notes on this recipe yet."
        notes.size == 1 && photos == 0 -> "The cook has kept 1 note on this recipe."
        photos == 0 -> "The cook has kept $count notes on this recipe."
        notes.size == 1 -> "The cook has kept 1 note on this recipe, with a photo."
        photos == 1 -> "The cook has kept $count notes on this recipe, 1 with a photo."
        else -> "The cook has kept $count notes on this recipe, $photos with photos."
    }
    line += when (val current = versions.firstOrNull()) {
        null -> " The recipe has no saved versions yet."
        else -> " The recipe has ${versions.size} saved version${if (versions.size == 1) "" else "s"}; " +
            "the current recipe is version ${current.version}."
    }
    return line
}
