package com.reciperepository.app.ai.flow

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.trimUnicode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The chat model's finished reply, before its proposal is checked. */
internal data class ChatReply(val reply: String, val label: String)

// Port of pi/recipe-worker.ts::extractJson
/** The first JSON object in a model reply, which may be fenced or have prose around it. */
internal fun extractJson(text: String): JsonElement? {
    var start = text.indexOf('{')
    while (start >= 0) {
        val end = closingBrace(text, start)
        if (end >= 0) {
            val parsed = runCatching { AppJson.parseToJsonElement(text.substring(start, end + 1)) }.getOrNull()
            if (parsed != null) return parsed
        }
        start = text.indexOf('{', start + 1)
    }
    return null
}

/** The brace closing the object that opens at [start], skipping braces in JSON strings. */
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
            if (depth == 0) return at
        }
        at++
    }
    return -1
}

private val CITE_TAG = Regex("</?cite\\b[^>]*>", RegexOption.IGNORE_CASE)
private val RUN_OF_BLANKS = Regex("[ \\t]{2,}")

/** Text without the cite tags Claude's web search wraps around quotes. */
internal fun withoutCiteTags(text: String): String =
    text.replace(CITE_TAG, "").replace(RUN_OF_BLANKS, " ").trimUnicode()

// Port of pi/recipe-worker.ts::chatReply
/**
 * The model's chat reply. A JSON object gives the answer and the change's
 * label; a model that ignored the format and wrote prose has that prose taken
 * as the answer.
 */
internal fun parseChatReply(text: String): ChatReply {
    val fields = extractJson(text) as? JsonObject
    val reply = when (val value = fields?.get("reply")) {
        is JsonArray -> value.filterIsInstance<JsonPrimitive>()
            .filter { it.isString }
            .map { it.content.trimUnicode() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")

        is JsonPrimitive -> if (value.isString) value.content.trimUnicode() else text.trimUnicode()
        else -> text.trimUnicode()
    }
    val plain = withoutCiteTags(reply)
    if (plain.isEmpty()) throw AiFailure.Output("The model returned an empty chat answer.")
    val label = (fields?.get("label") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trimUnicode().orEmpty()
    return ChatReply(plain, label)
}
