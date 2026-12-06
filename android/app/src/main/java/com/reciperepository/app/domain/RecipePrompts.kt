package com.reciperepository.app.domain

import java.net.URI
import java.net.URISyntaxException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Prompt and reply text of the AI worker: the generation request wrapper, the
 * cleaner's evidence block, search-source verification, and the chat's system
 * prompt. Port of pi/recipe-worker.ts and src/ai.rs::CHAT_SYSTEM_PROMPT. The
 * prompts are copied verbatim; they are tuned, not prose.
 */

/** Reasoning effort a provider request may ask for. */
enum class ReasoningEffort(val wire: String) {
    Low("low"),
    Medium("medium"),
    High("high"),
    XHigh("xhigh"),
    Max("max"),
    ;

    companion object {
        fun of(value: String): ReasoningEffort? = entries.firstOrNull { it.wire == value }
    }
}

// Port of pi/recipe-worker.ts::normalizeEffort
/** A request's effort: missing or blank means "low"; an unknown value is refused loudly. */
fun normalizeEffort(value: String?): ReasoningEffort {
    if (value == null) {
        return ReasoningEffort.Low
    }
    val effort = value.trimUnicode().lowercase()
    if (effort.isEmpty()) {
        return ReasoningEffort.Low
    }
    return ReasoningEffort.of(effort) ?: throw AppError.BadRequest("Invalid reasoningEffort: $value")
}

private const val RECIPE_JSON_INSTRUCTION: String = """Return only one JSON object with this shape:
{
  "recipe": { ...the supplied recipe schema... },
  "sources": [{ "title": "source title", "url": "https://source.example" }]
}
Do not use Markdown fences or add prose before or after the JSON."""

// Port of pi/recipe-worker.ts::recipePrompt
/** The system prompt for one generation request, with the search posture's closing instruction. */
fun recipePrompt(systemPrompt: String, searchMode: SearchMode = SearchMode.Off): String = when (searchMode) {
    SearchMode.GapFill -> "$systemPrompt\n\nThe native web_search tool is available but not required for this request. " +
        "The material you are given comes from an imported social video and can be incomplete, garbled, or misleading; " +
        "use web_search when it is needed to fill gaps or resolve contradictions, then list every source that materially informed the recipe." +
        "\n\n$RECIPE_JSON_INSTRUCTION"
    SearchMode.Grounded -> "$systemPrompt\n\nThe native web_search tool is enabled for this request. Research before preparing the recipe. " +
        "Use only URLs cited by the native search response in sources; list every source that materially informed the recipe." +
        "\n\n$RECIPE_JSON_INSTRUCTION"
    SearchMode.Off -> "$systemPrompt\n\n$RECIPE_JSON_INSTRUCTION\nUse an empty sources array."
}

private const val CLEANER_SCALAR_MAX = 800
private const val CLEANER_ITEMS_MAX = 80
private const val CLEANER_TEXT_MAX = 24_000

// Port of pi/recipe-worker.ts::formatRecipeEvidence
/**
 * The video cleaner's constrained JSON as a small, known-field-only text block. Unknown
 * response fields and prose are discarded rather than passed on to the recipe model.
 */
fun formatRecipeEvidence(value: JsonElement): Result<String> {
    val wrapped = (value as? JsonObject)?.get("recipeEvidence")
    val root = if (wrapped == null || wrapped is JsonNull) value else wrapped
    if (root !is JsonObject) {
        return Result.failure(AppError.Ai())
    }
    val title = cleanerScalar(root["title"])
    val servings = cleanerScalar(root["servings"])
    val ingredients = cleanerList(root["ingredients"])
    val steps = cleanerList(root["steps"])
    val timings = cleanerList(root["timings"])
    val notes = cleanerList(root["relevant_notes"].takeUnless { it is JsonNull } ?: root["relevantNotes"])
    if (ingredients.isEmpty() && steps.isEmpty()) {
        return Result.failure(AppError.Ai())
    }
    val lines = mutableListOf<String>()
    if (title.isNotEmpty()) {
        lines.add("Dish: $title")
    }
    if (servings.isNotEmpty()) {
        lines.add("Servings: $servings")
    }
    if (ingredients.isNotEmpty()) {
        lines.add("Ingredients:")
        lines.addAll(ingredients.map { "- $it" })
    }
    if (steps.isNotEmpty()) {
        lines.add("Method:")
        lines.addAll(steps.mapIndexed { index, step -> "${index + 1}. $step" })
    }
    if (timings.isNotEmpty()) {
        lines.add("Timings and temperatures:")
        lines.addAll(timings.map { "- $it" })
    }
    if (notes.isNotEmpty()) {
        lines.add("Relevant recipe notes:")
        lines.addAll(notes.map { "- $it" })
    }
    val text = lines.joinToString("\n").trimUnicode()
    return if (text.length > CLEANER_TEXT_MAX) Result.failure(AppError.Ai()) else Result.success(text)
}

// Port of pi/recipe-worker.ts::cleanedEvidence
/** The cleaner's reply reduced to the known evidence fields; the reply may be fenced or surrounded by prose. */
fun cleanedEvidence(text: String): Result<String> {
    val value = extractJson(text) ?: return Result.failure(AppError.Ai())
    return formatRecipeEvidence(value)
}

private fun cleanerScalar(value: JsonElement?): String {
    val string = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return ""
    return cleanerText(string)
}

private fun cleanerText(text: String): String =
    text.replace('\u0000', ' ').trimUnicode().take(CLEANER_SCALAR_MAX)

private fun cleanerList(value: JsonElement?): List<String> {
    val values = when (value) {
        is JsonArray -> value.toList()
        is JsonPrimitive -> if (value.isString) listOf(value) else emptyList()
        else -> emptyList()
    }
    return values
        .flatMap { cleanerEntries(it) }
        .map(::cleanerText)
        .filter { it.isNotEmpty() }
        .take(CLEANER_ITEMS_MAX)
}

private fun cleanerEntries(value: JsonElement): List<String> {
    if (value is JsonPrimitive && value.isString) {
        return listOf(value.content)
    }
    if (value !is JsonObject) {
        return emptyList()
    }
    val direct = listOf("text", "step", "instruction", "fact")
        .firstNotNullOfOrNull { key -> value[key]?.takeIf { it !is JsonNull } }
    if (direct != null) {
        val text = (direct as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return emptyList()
        if (text.isNotEmpty()) {
            return listOf(text)
        }
    }
    val amount = value.stringField("amount") ?: value.stringField("quantity") ?: ""
    val unit = value.stringField("unit") ?: ""
    val name = value.stringField("name") ?: value.stringField("ingredient") ?: ""
    return listOf(
        listOf(amount, unit, name).filter { it.trimUnicode().isNotEmpty() }.joinToString(" "),
    )
}

private fun JsonObject.stringField(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The first JSON object in a model reply, which may be fenced or have prose around it. */
private fun extractJson(text: String): JsonElement? {
    var start = text.indexOf('{')
    while (start >= 0) {
        val end = closingBrace(text, start)
        if (end >= 0) {
            val parsed = runCatching { AppJson.parseToJsonElement(text.substring(start, end + 1)) }.getOrNull()
            if (parsed != null) {
                return parsed
            }
        }
        start = text.indexOf('{', start + 1)
    }
    return null
}

/** The index of the brace that closes the object opening at [start], with braces in JSON strings skipped. */
private fun closingBrace(text: String, start: Int): Int {
    var depth = 0
    var inString = false
    var at = start
    while (at < text.length) {
        val c = text[at]
        if (inString) {
            if (c == '\\') {
                at++
            } else if (c == '"') {
                inString = false
            }
        } else if (c == '"') {
            inString = true
        } else if (c == '{') {
            depth++
        } else if (c == '}') {
            depth--
            if (depth == 0) {
                return at
            }
        }
        at++
    }
    return -1
}

// Port of pi/recipe-worker.ts::verifiedSources
/**
 * The model's claimed sources grounded against the citations the search surfaced. When
 * citations exist, only exact URL matches survive; without them, claimed http(s) URLs are
 * accepted as-is only when [acceptUnverifiable] (optional gap-fill attribution).
 */
fun verifiedSources(claimed: JsonElement?, citations: Map<String, String>, acceptUnverifiable: Boolean): List<Source> {
    val seen = HashSet<String>()
    val claims = ArrayList<Source>()
    for (entry in (claimed as? JsonArray).orEmpty()) {
        if (entry !is JsonObject) {
            continue
        }
        val url = normalizeSourceUrl(entry.stringField("url")) ?: continue
        if (!seen.add(url)) {
            continue
        }
        claims.add(Source(title = entry.stringField("title")?.trimUnicode() ?: "", url = url))
    }
    val verified = claims
        .filter { citations.containsKey(it.url) }
        .map { Source(title = it.title.ifEmpty { citations[it.url] ?: it.url }, url = it.url) }
    if (verified.isNotEmpty() || citations.isNotEmpty() || !acceptUnverifiable) {
        return verified
    }
    return claims.map { Source(title = it.title.ifEmpty { it.url }, url = it.url) }
}

/** Canonicalizes URLs before citation matching: no fragment, no trailing slash. */
private fun normalizeSourceUrl(value: String?): String? {
    val raw = value?.trimUnicode().orEmpty()
    if (raw.isEmpty()) {
        return null
    }
    val url = try {
        URI(raw)
    } catch (_: URISyntaxException) {
        return null
    }
    val scheme = url.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") {
        return null
    }
    val host = url.host ?: return null
    var path = url.rawPath.orEmpty()
    if (path.length > 1) {
        path = path.trimEnd('/')
    }
    if (path.isEmpty()) {
        path = "/"
    }
    val user = url.rawUserInfo?.let { "$it@" } ?: ""
    val port = if (url.port == -1) "" else ":${url.port}"
    val query = url.rawQuery?.let { "?$it" } ?: ""
    return "$scheme://$user${host.lowercase()}$port$path$query"
}

/** How the provider's own web search is asked one question. */
const val HOSTED_SEARCH_PROMPT: String = "You look things up on the web for a cooking assistant. Search the web for the request, then reply in plain text: the facts that answer it, short and specific, then the URLs of the pages you used, one per line. Do not answer from memory without searching."

// Port of src/ai.rs::CHAT_SYSTEM_PROMPT
/** How the recipe chat answers: the recipe and conversation ride in the prompt. */
const val CHAT_SYSTEM_PROMPT: String = """You are the cooking assistant inside a recipe app. The cook is looking at one of their saved recipes, given below as JSON, and asks you about it: substitutions, timing, technique, scaling, storage, serving ideas, and so on.

Answer the latest question in plain text without Markdown: a few short sentences, or a short list with one item per line. Be practical and specific to this recipe, use its own units, and refer to its steps by number. If the question has nothing to do with cooking or this recipe, say briefly that you can only help with the recipe.

The cook may also come back after cooking to say how it went ("it came out too salty", "the base was soggy", "it took twice as long") and ask what to do next time. Then read their notes first, work out the most likely causes from the recipe and what they describe, and give a short list of specific adjustments for next time, tied to the steps and amounts. Ask a question back only when you cannot tell what went wrong. Mention that you can make the adjustments in the recipe, or that they can keep your answer as a note.

You have tools for what the cook has kept with this recipe. recipe_notes lists their notes: each is about the whole recipe or about one saved version, and some have a photo. note_photo shows a note's photo. recipe_version shows a saved version of the recipe. Read the notes whenever they could matter: the cook has cooked it before, asks about next time, mentions a note or photo, or asks what changed. A note about an older version describes that version, which may differ from the current recipe, so check the version before relying on its amounts.

You may also be able to search the web with search_web. Search when the answer depends on facts you are not sure of: a particular product or brand, an unfamiliar ingredient or regional dish, a safe cooking temperature, a substitution ratio you would otherwise guess. Do not search for what the recipe, the notes, or ordinary cooking knowledge already answers, and search at most a few times per answer. Search too when the cook asks you to look something up or research it. Whenever you searched, list the pages you relied on as `sources` in answer (each with its title and the URL exactly as the search returned it); the app shows them under your reply, so do not write URLs or a list of sources in the reply itself.

show_recipe shows the recipe as your edits have left it, numbered; it changes nothing. You can also edit the recipe with the edit tools (change_details, add_ingredient, change_ingredient, remove_ingredient, move_ingredient, add_step, change_step, remove_step, move_step), but only when the cook asks you to change, adapt, or save something in it (for example "make it vegan", "scale it to 6", "use butter instead", "add that to the recipe"). A question such as "can I use butter?" is not a request: answer it, and you may offer to make the change. The edits do not save anything: the cook sees every change you made and accepts or denies them all together. When the cook asks for a change:
- make every edit it needs, so the recipe reads correctly as a whole: when an ingredient's amount or name changes, change the ingredient lines of the steps that list it too, and rewrite step text that mentions it;
- ingredients and steps are numbered from 1 in their current order, and each edit tool answers with the list as it now stands, so use those numbers for the next edit;
- keep everything the cook did not ask to change exactly as it is, and never call an edit tool to look at the recipe or to test it: use show_recipe;
- give answer a "label": a one- or two-word name for what changes, in sentence case, such as "Made vegan", "Serves 6", "Less salt", or "Butter swap";
- in the reply, say briefly what you changed and why, and that the cook can accept or deny it below. Never say the recipe has been saved.
Without edits, leave the label empty.

When you are done, call the answer tool once, last, with your reply (and the label when you made edits). Do not write the reply as text outside it, and call no other tool to finish."""
