package com.reciperepository.app.domain.sync

import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.ChatProposal
import com.reciperepository.app.domain.RecipeSnapshot
import com.reciperepository.app.domain.SnapshotIngredient
import com.reciperepository.app.domain.SnapshotStep
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.cleanPlateName
import com.reciperepository.app.domain.servingChoices
import com.reciperepository.app.domain.trimUnicode
import com.reciperepository.app.search.Shelf
import java.time.OffsetDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement

/** The four document kinds in sync/v1. */
enum class SyncKind(val wire: String) {
    Recipe("recipe"),
    Version("version"),
    Note("note"),
    Chat("chat");

    companion object {
        fun parse(value: String): SyncKind? = entries.firstOrNull { it.wire == value }
    }
}

/** Exact JSON for sync bodies and envelopes: nulls are written as the contract shows them. */
val SyncJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = true
}

@Serializable
data class RecipeDocIngredient(
    val id: String = "",
    val name: String = "",
    val quantity: String = "",
    val unit: String = "",
    val optional: Boolean = false,
)

@Serializable
data class RecipeDocStep(
    val id: String = "",
    val text: String = "",
    val ingredients: List<String> = emptyList(),
)

@Serializable
data class RecipeDoc(
    val title: String = "",
    val plateName: String = "",
    val description: String = "",
    val servings: Long? = null,
    val servingChoices: List<Long> = emptyList(),
    val prepMinutes: Long? = null,
    val cookMinutes: Long? = null,
    val folder: String = "",
    val cuisine: String = "",
    val ingredients: List<RecipeDocIngredient> = emptyList(),
    val steps: List<RecipeDocStep> = emptyList(),
    val sources: List<Source> = emptyList(),
    val chartJson: String = "",
    val photo: String? = null,
    val createdAt: String = "",
    val updatedAt: String = "",
)

@Serializable
data class VersionDoc(
    val recipeId: String = "",
    val number: Long = 0,
    val label: String = "",
    val snapshot: JsonElement,
    val createdAt: String = "",
)

@Serializable
data class NoteDoc(
    val recipeId: String = "",
    val version: Long? = null,
    val body: String = "",
    val photo: String? = null,
    val chatMessageId: String? = null,
    val createdAt: String = "",
    val updatedAt: String = "",
)

@Serializable
data class ChatDoc(
    val recipeId: String = "",
    val role: String = "",
    val content: String = "",
    val status: String = "done",
    val changeLabel: String = "",
    val changeState: String = "",
    val proposal: JsonElement? = null,
    val proposalBase: String = "",
    val sources: List<Source> = emptyList(),
    val createdAt: String = "",
)

/** Blob ids in sync/v1 are 64 lowercase hex characters. */
internal fun isBlobId(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

private fun requireWebLink(url: String, label: String): String {
    require(url.startsWith("http://") || url.startsWith("https://")) { "$label is not a web link" }
    return url
}

private fun requireTimestamp(value: String, label: String): String {
    val text = value.trimUnicode()
    require(text.isNotEmpty()) { "$label has no valid date" }
    try {
        OffsetDateTime.parse(text)
    } catch (_: java.time.DateTimeException) {
        throw IllegalArgumentException("$label has no valid date")
    }
    return text
}

/**
 * Validates and normalises a recipe body with the same rules as the JSON
 * import (`transfer.rs::checked`). Fails with a reader-facing reason.
 */
fun checkedRecipe(doc: RecipeDoc): RecipeDoc {
    val title = doc.title.trimUnicode()
    require(title.isNotEmpty()) { "the title is required" }
    fun nonNegative(value: Long?, label: String): Long? {
        require(value == null || value >= 0) { "$label cannot be negative" }
        return value
    }
    val servings = nonNegative(doc.servings, "servings")
    val ingredients = doc.ingredients.mapIndexed { index, item ->
        val name = item.name.trimUnicode()
        require(name.isNotEmpty()) { "ingredient ${index + 1} has no name" }
        require(item.id.isNotEmpty()) { "ingredient ${index + 1} has no id" }
        RecipeDocIngredient(
            id = item.id,
            name = name,
            quantity = item.quantity.trimUnicode(),
            unit = item.unit.trimUnicode(),
            optional = item.optional,
        )
    }
    val steps = doc.steps.mapIndexed { index, step ->
        val text = step.text.trimUnicode()
        require(text.isNotEmpty()) { "step ${index + 1} has no text" }
        require(step.id.isNotEmpty()) { "step ${index + 1} has no id" }
        RecipeDocStep(
            id = step.id,
            text = text,
            ingredients = step.ingredients.map { it.trimUnicode() }.filter { it.isNotEmpty() },
        )
    }
    val seen = HashSet<String>()
    val sources = doc.sources.mapIndexedNotNull { index, source ->
        val url = requireWebLink(source.url.trimUnicode(), "source ${index + 1}")
        if (seen.add(url)) Source(source.title.trimUnicode(), url) else null
    }
    doc.photo?.let { require(isBlobId(it)) { "the photo id is invalid" } }
    val createdAt = requireTimestamp(doc.createdAt, "the recipe")
    val updatedAt = requireTimestamp(doc.updatedAt, "the recipe")
    return RecipeDoc(
        title = title,
        plateName = cleanPlateName(doc.plateName.trimUnicode()),
        description = doc.description.trimUnicode(),
        servings = servings,
        servingChoices = servingChoices(servings, doc.servingChoices),
        prepMinutes = nonNegative(doc.prepMinutes, "prep time"),
        cookMinutes = nonNegative(doc.cookMinutes, "cook time"),
        folder = Shelf.Folders.pinnable(doc.folder.trimUnicode())?.slug.orEmpty(),
        cuisine = Shelf.Cuisines.pinnable(doc.cuisine.trimUnicode())?.slug.orEmpty(),
        ingredients = ingredients,
        steps = steps,
        sources = sources,
        chartJson = doc.chartJson,
        photo = doc.photo,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
}

fun checkedVersion(doc: VersionDoc): VersionDoc {
    require(doc.recipeId.isNotBlank()) { "version ${doc.number} has no recipe" }
    require(doc.number >= 1) { "saved version must be numbered 1 or more" }
    val snapshot = runCatching { AppJson.decodeFromJsonElement<RecipeSnapshot>(doc.snapshot) }
        .getOrNull()
        ?.takeIf { it.schemaVersion == 1 }
    requireNotNull(snapshot) { "version ${doc.number} has a snapshot that could not be read" }
    return doc.copy(
        label = doc.label.trimUnicode(),
        createdAt = requireTimestamp(doc.createdAt, "version ${doc.number}"),
    )
}

fun checkedNote(doc: NoteDoc): NoteDoc {
    require(doc.recipeId.isNotBlank()) { "the note has no recipe" }
    require(doc.version == null || doc.version >= 1) { "the note is about an unknown version" }
    val body = doc.body.trimUnicode().replace("\r\n", "\n")
    require(body.isNotEmpty() || doc.photo != null) { "the note has no text and no photo" }
    doc.photo?.let { require(isBlobId(it)) { "the note photo id is invalid" } }
    doc.chatMessageId?.let { require(it.isNotBlank()) { "the note points at an empty chat message" } }
    return doc.copy(
        body = body,
        createdAt = requireTimestamp(doc.createdAt, "the note"),
        updatedAt = requireTimestamp(doc.updatedAt, "the note"),
    )
}

private val CHAT_ROLES = setOf("user", "assistant", "change")
private val CHAT_STATUSES = setOf("done", "failed", "needs_settings")
private val CHAT_CHANGE_STATES = setOf("", "ready", "applied", "discarded", "failed")

fun checkedChat(doc: ChatDoc): ChatDoc {
    require(doc.recipeId.isNotBlank()) { "the chat message has no recipe" }
    require(doc.role in CHAT_ROLES) { "the chat message has an unknown role" }
    require(doc.status in CHAT_STATUSES) { "the chat message has an unknown status" }
    require(doc.changeState in CHAT_CHANGE_STATES) { "the chat message has an unknown change state" }
    doc.proposal?.let {
        val readable = runCatching { AppJson.decodeFromJsonElement<ChatProposal>(it) }.isSuccess
        require(readable) { "the chat proposal could not be read" }
    }
    val sources = doc.sources.mapIndexed { index, source ->
        Source(source.title.trimUnicode(), requireWebLink(source.url.trimUnicode(), "chat source ${index + 1}"))
    }
    return doc.copy(
        content = doc.content,
        changeLabel = doc.changeLabel.trimUnicode(),
        sources = sources,
        createdAt = requireTimestamp(doc.createdAt, "the chat message"),
    )
}

/** The snapshot a recipe body becomes when kept as a version. */
fun recipeSnapshotOf(doc: RecipeDoc): RecipeSnapshot = RecipeSnapshot(
    schemaVersion = 1,
    title = doc.title,
    plateName = doc.plateName,
    description = doc.description,
    servings = doc.servings,
    prepMinutes = doc.prepMinutes,
    cookMinutes = doc.cookMinutes,
    ingredients = doc.ingredients.map { SnapshotIngredient(it.name, it.quantity, it.unit, it.optional) },
    steps = doc.steps.map { SnapshotStep(it.text, it.ingredients) },
)
