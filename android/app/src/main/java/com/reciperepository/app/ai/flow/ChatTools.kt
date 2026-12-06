package com.reciperepository.app.ai.flow

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.provider.Completion
import com.reciperepository.app.ai.provider.CompletionRequest
import com.reciperepository.app.ai.provider.ModelMessage
import com.reciperepository.app.ai.provider.ToolCall
import com.reciperepository.app.ai.provider.ToolResult
import com.reciperepository.app.ai.redact
import com.reciperepository.app.ai.search.WebSearch
import com.reciperepository.app.ai.search.WebSearchConfig
import com.reciperepository.app.ai.search.formatSearchResults
import com.reciperepository.app.ai.search.normalizeSourceUrl
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.EDIT_TOOLS
import com.reciperepository.app.domain.HOSTED_SEARCH_PROMPT
import com.reciperepository.app.domain.RecipeProposal
import com.reciperepository.app.domain.RecipeSnapshot
import com.reciperepository.app.domain.ReasoningEffort
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.ToolDefinition
import com.reciperepository.app.domain.draftChanged
import com.reciperepository.app.domain.isEditTool
import com.reciperepository.app.domain.runEditTool
import com.reciperepository.app.domain.trimUnicode
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.math.floor

/*
 * The recipe chat's read tools and the loop that answers one turn. Port of the
 * chat half of pi/recipe-worker.ts: the tools, their results, the search tools
 * and the answer tool. Tool text is copied verbatim; it is tuned behaviour.
 */

/** Model turns that may call tools before the chat must answer. */
private const val CHAT_TOOL_ROUNDS = 8

/** Searches one chat answer may run. */
private const val CHAT_SEARCHES = 3

/** Most sources one chat answer shows. */
private const val CHAT_SOURCES = 8

/** The reply shown when the model ran out of tool turns mid-edit. */
private const val CHAT_ROUNDS_OUT_REPLY =
    "I ran out of steps before I could finish, so these changes may be incomplete. Check them carefully, then accept or deny them."

private const val ANSWER_TOOL_NAME = "answer"

/** One of the cook's notes, as the chat's tools read it. */
internal data class LibraryNote(
    val version: Long?,
    val createdAt: String,
    val text: String,
    val hasPhoto: Boolean,
)

/** One saved version the tools may open. */
internal data class LibraryVersion(
    val version: Long,
    val label: String,
    val createdAt: String,
    val recipe: RecipeSnapshot,
)

/** What the chat's tools can read (src/chat.rs::chat_library). */
internal data class ChatLibrary(
    val notes: List<LibraryNote>,
    val versions: List<LibraryVersion>,
    val currentVersion: Long?,
)

/** The chat's finished reply and what it did about changing the recipe. */
internal data class ChatAnswer(
    val reply: String,
    val label: String,
    val proposal: RecipeProposal?,
    val sources: List<Source>,
)

/** One tool loop's raw result, before `chatReply` reads the answer out of it. */
private data class ChatTurn(val text: String, val proposal: RecipeProposal?, val sources: List<Source>)

/** How the chat's search_web tool answers. */
internal sealed interface ChatSearch {

    suspend fun search(query: String): String

    /** The provider's own web search, answered by one extra model call. */
    class Hosted(private val complete: suspend (CompletionRequest) -> Completion) : ChatSearch {
        override suspend fun search(query: String): String = hostedSearchAnswer(complete, query)
    }

    /** The cook's search API key, answered outside the model. */
    class Api(private val config: WebSearchConfig, private val webSearch: WebSearch) : ChatSearch {
        val apiKey: String get() = config.apiKey

        override suspend fun search(query: String): String =
            formatSearchResults(query, webSearch.search(config, query))
    }
}

private fun parameters(required: List<String> = emptyList(), properties: JsonObject): JsonObject =
    buildJsonObject {
        put("type", "object")
        put("properties", properties)
        put("required", JsonArray(required.map(::JsonPrimitive)))
    }

private fun string(description: String, minLength: Int? = null): JsonObject = buildJsonObject {
    put("type", "string")
    if (minLength != null) put("minLength", minLength)
    if (description.isNotEmpty()) put("description", description)
}

private fun integer(description: String): JsonObject = buildJsonObject {
    put("type", "integer")
    put("minimum", 1)
    put("description", description)
}

// Port of pi/recipe-worker.ts::CHAT_TOOLS
/** The chat's read-only tools, answered from the request's library. */
internal val CHAT_TOOLS: List<ToolDefinition> = listOf(
    ToolDefinition(
        name = "recipe_notes",
        description = "List the notes the cook has kept on this recipe, newest first: when each was written, whether it is about the whole recipe or one saved version, its text, and whether it has a photo.",
        parameters = parameters(properties = buildJsonObject {}),
    ),
    ToolDefinition(
        name = "note_photo",
        description = "Look at the photo attached to one of the cook's notes.",
        parameters = parameters(
            properties = buildJsonObject { put("note", integer("The note's number from recipe_notes.")) },
            required = listOf("note"),
        ),
    ),
    ToolDefinition(
        name = "recipe_version",
        description = "Read one saved version of the recipe as JSON, to see exactly what the cook made when a note is about that version.",
        parameters = parameters(
            properties = buildJsonObject { put("version", integer("The version number.")) },
            required = listOf("version"),
        ),
    ),
)

// Port of pi/recipe-worker.ts::ANSWER_TOOL
/** How the model hands over its finished reply. */
internal val ANSWER_TOOL: ToolDefinition = ToolDefinition(
    name = ANSWER_TOOL_NAME,
    description = "Give the cook your reply. Call it once, last, when you are done (after any lookups and edits).",
    parameters = parameters(
        properties = buildJsonObject {
            put("reply", string("Your answer to the cook, in plain text.", minLength = 1))
            put("label", string("A one- or two-word name for the edits you made, or empty without edits."))
            put(
                "sources",
                buildJsonObject {
                    put("type", "array")
                    put(
                        "items",
                        buildJsonObject {
                            put("type", "object")
                            put("properties", buildJsonObject {
                                put("title", string("The page's title."))
                                put("url", string("The page's URL, exactly as a web search returned it."))
                            })
                            put("required", JsonArray(listOf(JsonPrimitive("title"), JsonPrimitive("url"))))
                        },
                    )
                    put("description", "The web pages from search_web that your answer relied on; empty or left out when you did not search.")
                },
            )
        },
    ),
)

// Port of pi/recipe-worker.ts::WEB_SEARCH_TOOL
/** The search tool for models without web search of their own. */
internal val WEB_SEARCH_TOOL: ToolDefinition = ToolDefinition(
    // Not "web_search": Anthropic gives that name to its own server tool.
    name = "search_web",
    description = "Search the web. Returns what the pages say, with their URLs. Search only when it matters, at most a few times per answer.",
    parameters = parameters(
        properties = buildJsonObject { put("query", string("What to search for.", minLength = 1)) },
        required = listOf("query"),
    ),
)

// Port of pi/recipe-worker.ts::formatChatNotes
/** The recipe_notes listing: each note with when, what it is about, and its photo. */
internal fun formatChatNotes(library: ChatLibrary): String {
    if (library.notes.isEmpty()) return "The cook has not kept any notes on this recipe."
    return library.notes.mapIndexed { index, note ->
        val header = listOfNotNull(
            "Note ${index + 1}",
            note.createdAt.takeIf { it.isNotEmpty() }?.let { "written $it" },
            noteSubject(library, note.version),
            if (note.hasPhoto) "has a photo (note_photo)" else null,
        ).joinToString(" · ")
        val text = note.text.trimUnicode()
        if (text.isEmpty()) "$header\n(photo only)" else "$header\n$text"
    }.joinToString("\n\n")
}

/** What a note is about, in words. */
private fun noteSubject(library: ChatLibrary, version: Long?): String {
    if (version == null) return "about the whole recipe"
    val saved = library.versions.firstOrNull { it.version == version }
    val label = saved?.label?.takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
    return if (version == library.currentVersion) {
        "about version $version$label, which is the current recipe"
    } else {
        "about version $version$label"
    }
}

// Port of pi/recipe-worker.ts::runChatTool
/** Runs one chat read tool against the library. Numbers may arrive as numeric strings. */
internal fun runChatTool(library: ChatLibrary, call: ToolCall): ToolResult = when (call.name) {
    "recipe_notes" -> ToolResult(call.id, formatChatNotes(library))
    "note_photo" -> notePhoto(library, call)
    "recipe_version" -> recipeVersion(library, call)
    else -> ToolResult(call.id, "There is no tool ${call.name}. When you are done, call answer with your reply.", true)
}

private fun notePhoto(library: ChatLibrary, call: ToolCall): ToolResult {
    val number = whole(call.arguments["note"])
    val note = number?.let { library.notes.getOrNull(it - 1) }
        ?: return ToolResult(call.id, "There is no note ${display(call.arguments["note"])}. Call recipe_notes for the list.", true)
    if (!note.hasPhoto) return ToolResult(call.id, "Note $number has no photo.", true)
    // The client protocol carries text only: every model is treated as unable to view images.
    return ToolResult(call.id, "This model cannot view photos; work from the note's text.", true)
}

private fun recipeVersion(library: ChatLibrary, call: ToolCall): ToolResult {
    val version = whole(call.arguments["version"])?.toLong()
    val saved = library.versions.firstOrNull { it.version == version }
        ?: return ToolResult(
            call.id,
            "Version ${display(call.arguments["version"])} is not available. " +
                "Saved versions: ${library.versions.joinToString(", ") { it.version.toString() }.ifEmpty { "none" }}.",
            true,
        )
    val body = buildJsonObject {
        put("version", saved.version)
        put("label", saved.label)
        put("savedAt", saved.createdAt)
        put("current", saved.version == library.currentVersion)
        put("recipe", AppJson.encodeToJsonElement(saved.recipe))
    }
    return ToolResult(call.id, body.toString())
}

// Port of pi/recipe-worker.ts::chatSources
/**
 * The sources an answer shows: the pages it claimed that a search really
 * returned, or when it claimed none, the first pages the searches returned.
 */
internal fun chatSources(claimed: JsonElement?, seen: Map<String, String>): List<Source> {
    val picked = LinkedHashMap<String, String>()
    for (entry in (claimed as? JsonArray).orEmpty()) {
        val fields = entry as? JsonObject ?: continue
        val url = normalizeSourceUrl((fields["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content) ?: continue
        if (!seen.containsKey(url) || picked.containsKey(url)) continue
        picked[url] = (fields["title"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trimUnicode().orEmpty()
    }
    if (picked.isEmpty()) {
        for (url in seen.keys) picked[url] = ""
    }
    return picked.entries.take(CHAT_SOURCES).map { (url, title) ->
        Source(title = title.ifEmpty { seen[url].orEmpty().ifEmpty { sourceHost(url) } }, url = url)
    }
}

private fun sourceHost(url: String): String = url.toHttpUrlOrNull()?.host?.removePrefix("www.") ?: url

private val URL_IN_TEXT = Regex("https?://[^\\s<>\"')\\]]+")
private val LIST_TITLE = Regex("^\\d+\\.\\s+(.+)$")
private val TRAILING_PUNCTUATION = Regex("[.,;:!?]+$")

// Port of pi/recipe-worker.ts::searchResultPages
/** The pages named in one search result, titled by the numbered line above them when it is a list. */
internal fun searchResultPages(text: String): Map<String, String> {
    val pages = LinkedHashMap<String, String>()
    val lines = text.split("\n")
    lines.forEachIndexed { index, line ->
        for (match in URL_IN_TEXT.findAll(line)) {
            val url = normalizeSourceUrl(match.value.replace(TRAILING_PUNCTUATION, "")) ?: continue
            val alone = line.trimUnicode() == match.value
            val title = if (alone && index > 0) {
                LIST_TITLE.find(lines[index - 1])?.groupValues?.get(1)?.trimUnicode().orEmpty()
            } else {
                ""
            }
            if (title.isNotEmpty() || !pages.containsKey(url)) pages[url] = title
        }
    }
    return pages
}

// Port of pi/recipe-worker.ts::hostedSearchAnswer
/** One lookup through the provider's own search. A failed or empty search is an error result. */
internal suspend fun hostedSearchAnswer(complete: suspend (CompletionRequest) -> Completion, query: String): String {
    val completion = complete(
        CompletionRequest(
            systemPrompt = HOSTED_SEARCH_PROMPT,
            messages = listOf(ModelMessage.User("Search the web for: $query")),
            reasoningEffort = ReasoningEffort.Low,
            hostedSearch = true,
        ),
    )
    val text = withoutCiteTags(completion.text)
    if (text.isEmpty()) throw AiFailure.Output("The web search came back empty.")
    return "Web search for \"$query\":\n$text"
}

// Port of pi/recipe-worker.ts::answerChat
/**
 * Answers one chat turn: the model may look up the library, search the web,
 * and edit a copy of the recipe for at most CHAT_TOOL_ROUNDS turns, then must
 * answer. Edits that changed anything become the proposal.
 */
internal suspend fun answerChat(
    complete: suspend (CompletionRequest) -> Completion,
    systemPrompt: String,
    prompt: String,
    library: ChatLibrary,
    search: ChatSearch?,
    recipe: RecipeProposal?,
    effort: ReasoningEffort,
): ChatAnswer {
    val turn = chatWithTools(complete, systemPrompt, prompt, library, search, recipe, effort)
    val reply = parseChatReply(turn.text)
    return ChatAnswer(
        reply = reply.reply,
        // Without edits there is nothing for the label to name.
        label = if (turn.proposal == null) "" else reply.label,
        proposal = turn.proposal,
        sources = turn.sources,
    )
}

private suspend fun chatWithTools(
    complete: suspend (CompletionRequest) -> Completion,
    systemPrompt: String,
    prompt: String,
    library: ChatLibrary,
    search: ChatSearch?,
    recipe: RecipeProposal?,
    effort: ReasoningEffort,
): ChatTurn {
    var draft = recipe
    val seen = LinkedHashMap<String, String>()
    val searcher: (suspend (String) -> String)? = search?.let { chosen ->
        { query ->
            val result = chosen.search(query)
            for ((url, title) in searchResultPages(result)) {
                if (title.isNotEmpty() || !seen.containsKey(url)) seen[url] = title
            }
            result
        }
    }
    val searchKey = (search as? ChatSearch.Api)?.apiKey.orEmpty()
    val tools = buildList {
        addAll(CHAT_TOOLS)
        if (searcher != null) add(WEB_SEARCH_TOOL)
        if (draft != null) addAll(EDIT_TOOLS)
        add(ANSWER_TOOL)
    }
    val messages = mutableListOf<ModelMessage>(ModelMessage.User(prompt))
    var searches = 0
    var emptyRetried = false
    var round = 0

    suspend fun runTool(call: ToolCall): ToolResult {
        if (call.name == ANSWER_TOOL_NAME) {
            return ToolResult(call.id, "Give answer your reply to the cook as `reply`.", true)
        }
        if (searcher != null && call.name == WEB_SEARCH_TOOL.name) {
            // A call without a query searches nothing, so it does not count.
            if (searchQuery(call).isNotEmpty()) searches += 1
            if (searches > CHAT_SEARCHES) {
                return ToolResult(
                    call.id,
                    "That is the most searches for one answer ($CHAT_SEARCHES). Answer now with what you found.",
                    true,
                )
            }
            return runSearchTool(searcher, call, searchKey)
        }
        val current = draft
        if (current != null && isEditTool(call.name)) {
            val outcome = runEditTool(current, call.name, call.arguments)
            draft = outcome.proposal
            return ToolResult(call.id, outcome.output, outcome.isError)
        }
        return runChatTool(library, call)
    }

    fun runEdits(calls: List<ToolCall>) {
        for (call in calls) {
            val current = draft ?: return
            if (isEditTool(call.name)) draft = runEditTool(current, call.name, call.arguments).proposal
        }
    }

    fun proposal(): RecipeProposal? {
        val original = recipe ?: return null
        val edited = draft ?: return null
        return edited.takeIf { draftChanged(original, it) }
    }

    while (true) {
        val request = CompletionRequest(
            systemPrompt = systemPrompt,
            messages = messages.toList(),
            tools = tools,
            reasoningEffort = effort,
        )
        var response = complete(request)
        if (!emptyRetried && response.text.isBlank() && response.toolCalls.isEmpty()) {
            // Claude now and then ends a turn with no block pi-ai keeps. Nothing new
            // went into the context, so asking the same request again is safe once.
            emptyRetried = true
            response = complete(request)
        }
        val calls = response.toolCalls
        if (calls.isEmpty()) {
            val claimed = (extractJson(response.text) as? JsonObject)?.get("sources")
            return ChatTurn(response.text, proposal(), chatSources(claimed, seen))
        }
        val finish = calls.firstNotNullOfOrNull { call -> answerReply(call)?.let { reply -> call to reply } }
        if (finish != null) {
            val (answerCall, reply) = finish
            // Edits called alongside the answer still count.
            runEdits(calls.filter { it !== answerCall })
            val label = (answerCall.arguments["label"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            val text = buildJsonObject {
                put("reply", reply)
                put("label", label)
            }.toString()
            return ChatTurn(text, proposal(), chatSources(answerCall.arguments["sources"], seen))
        }
        if (round == CHAT_TOOL_ROUNDS) {
            // The cook still gets the edits, this turn's included, to review.
            runEdits(calls)
            val edited = proposal()
                ?: throw AiFailure.Output("The model kept calling tools without answering.")
            val text = buildJsonObject {
                put("reply", CHAT_ROUNDS_OUT_REPLY)
                put("label", "")
            }.toString()
            return ChatTurn(text, edited, chatSources(null, seen))
        }
        messages += ModelMessage.Assistant(response.text, calls)
        for (call in calls) {
            val output = runTool(call)
            val content = if (round == CHAT_TOOL_ROUNDS - 1) {
                output.content + "\nThat was the last lookup or edit. Call answer now with your reply."
            } else {
                output.content
            }
            messages += ModelMessage.ToolResults(listOf(output.copy(content = content)))
        }
        round += 1
    }
}

/** The answer tool's reply text, or null when the call has no usable reply. */
private fun answerReply(call: ToolCall): String? {
    if (call.name != ANSWER_TOOL_NAME) return null
    val reply = (call.arguments["reply"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    return reply.takeIf { it.isNotBlank() }
}

private fun searchQuery(call: ToolCall): String =
    ((call.arguments["query"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "").trimUnicode()

private suspend fun runSearchTool(
    searcher: suspend (String) -> String,
    call: ToolCall,
    apiKey: String,
): ToolResult {
    val query = searchQuery(call)
    if (query.isEmpty()) return ToolResult(call.id, "Give search_web a query.", true)
    return try {
        ToolResult(call.id, searcher(query))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ToolResult(call.id, "${redact(e.message ?: "The web search failed.", apiKey)} Answer without the web.", true)
    }
}

private val NUMERIC_STRING = Regex("^\\s*\\d+\\s*$")

/** A whole number the model sent, as a number or as a numeric string ("2"). */
private fun whole(value: JsonElement?): Int? {
    val primitive = value as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    if (primitive.isString) {
        if (!NUMERIC_STRING.matches(primitive.content)) return null
        return primitive.content.trimUnicode().toIntOrNull()
    }
    val number = primitive.content.toDoubleOrNull() ?: return null
    if (!number.isFinite() || number != floor(number) || number !in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) {
        return null
    }
    return number.toInt()
}

/** A value as a tool result names it, as JavaScript's `String(value)` would. */
private fun display(value: JsonElement?): String = when (value) {
    null -> "undefined"
    JsonNull -> "null"
    is JsonPrimitive -> value.content
    else -> value.toString()
}
