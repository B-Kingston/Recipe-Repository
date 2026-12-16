package com.reciperepository.app.domain

import com.reciperepository.app.search.Shelf
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import java.time.OffsetDateTime
import java.util.Base64

/*
 * JSON import and export of recipes, in step with the web app's src/transfer.rs: one
 * interchange format serves both apps. Each recipe travels with its dish photo, notes
 * (and their photos), chat history, and version history; accounts and settings never do,
 * nor derived data (the cooking chart, embeddings, step moments, photo candidates, drafts,
 * pending chat proposals). Every imported recipe is a new one, with an "Imported from
 * JSON" version recorded on top of the imported history.
 *
 *   {"format":"recipe-repository","version":1,"exportedAt":"2026-12-08T10:00:00+00:00",
 *    "recipes":[{"title":"Shakshuka", "servings":4, "servingChoices":[1,2,4,6,8],
 *      "ingredients":[...], "steps":[...], "sources":[...],
 *      "photo":"<base64 of a JPEG>",
 *      "versions":[{"version":1,"label":"Recipe created with AI","createdAt":"<RFC3339>",
 *                   "snapshot":{"schemaVersion":1,"title":"Shakshuka", ...}}],
 *      "chat":[{"role":"user","content":"Can I use feta?","status":"done","changeLabel":"",
 *               "changeState":"","sources":[{"title":"..","url":"https://.."}],
 *               "createdAt":"<RFC3339>"}],
 *      "notes":[{"version":1,"body":"Less chilli.","photo":"<base64 of a JPEG>","chatMessage":0,
 *                "createdAt":"<RFC3339>","updatedAt":"<RFC3339>"}]}]}
 *
 * `photo`, `versions`, `chat`, and `notes` are optional. `versions` ascend by number; chat is
 * in conversation order (roles user, assistant, change; statuses done, failed, needs_settings;
 * change states "", applied, discarded, failed). A note's `version` is null for the whole
 * recipe, and its `chatMessage` is a 0-based index into that recipe's `chat` or null.
 * Photos are standard base64 of a JPEG; import normalises them as an uploaded photo.
 */

/** The envelope's `format` value: it says which app wrote the file. */
const val TRANSFER_FORMAT: String = "recipe-repository"

/** The interchange version this app reads and writes. */
const val TRANSFER_VERSION: Int = 1

/** One export file: the envelope and every recipe it carries. */
@Serializable
data class TransferFile(
    val format: String = TRANSFER_FORMAT,
    val version: Int = TRANSFER_VERSION,
    val exportedAt: String,
    val recipes: List<TransferRecipe>,
)

/** One recipe in the interchange format. Every field is optional on import. */
@Serializable
data class TransferRecipe(
    val title: String = "",
    val plateName: String = "",
    val description: String = "",
    val servings: Long? = null,
    val servingChoices: List<Long> = emptyList(),
    val prepMinutes: Long? = null,
    val cookMinutes: Long? = null,
    val folder: String = "",
    val cuisine: String = "",
    val ingredients: List<TransferIngredient> = emptyList(),
    val steps: List<TransferStep> = emptyList(),
    val sources: List<TransferSource> = emptyList(),
    /** Base64 of the dish photo's JPEG; omitted without one. */
    val photo: String? = null,
    val versions: List<TransferVersion> = emptyList(),
    val chat: List<TransferChat> = emptyList(),
    val notes: List<TransferNote> = emptyList(),
)

/** A saved version: the stored snapshot JSON as an object. */
@Serializable
data class TransferVersion(
    val version: Long = 0,
    val label: String = "",
    val createdAt: String = "",
    val snapshot: JsonElement = JsonNull,
)

/** A chat row. Proposals never travel. */
@Serializable
data class TransferChat(
    val role: String = "",
    val content: String = "",
    val status: String = "",
    val changeLabel: String = "",
    val changeState: String = "",
    val sources: List<TransferSource> = emptyList(),
    val createdAt: String = "",
)

/** A note; [chatMessage] indexes the recipe's `chat`, and [version] null means the whole recipe. */
@Serializable
data class TransferNote(
    val version: Long? = null,
    val body: String = "",
    val photo: String? = null,
    val chatMessage: Long? = null,
    val createdAt: String = "",
    val updatedAt: String = "",
)

@Serializable
data class TransferIngredient(
    val name: String = "",
    val quantity: String = "",
    val unit: String = "",
    val optional: Boolean = false,
)

@Serializable
data class TransferStep(val text: String = "", val ingredients: List<String> = emptyList())

@Serializable
data class TransferSource(val title: String = "", val url: String = "")

/** One checked recipe, ready to save as a new one. */
data class ImportRecipe(
    val title: String,
    val plateName: String,
    val description: String,
    val servings: Long?,
    val servingChoices: List<Long>,
    val prepMinutes: Long?,
    val cookMinutes: Long?,
    /** A dish folder slug the library knows, or "" to file the recipe automatically. */
    val folder: String,
    /** A cuisine slug the library knows, or "" to file the recipe automatically. */
    val cuisine: String,
    val ingredients: List<SnapshotIngredient>,
    val steps: List<SnapshotStep>,
    val sources: List<Source>,
    /** The dish photo's JPEG bytes: decoded from the file, then normalised before saving. */
    val photo: ByteArray? = null,
    val versions: List<ImportVersion> = emptyList(),
    val chat: List<ImportChat> = emptyList(),
    val notes: List<ImportNote> = emptyList(),
)

/** An imported saved version, keeping its number. */
data class ImportVersion(
    val version: Long,
    val label: String,
    val createdAt: String,
    val snapshot: RecipeSnapshot,
)

/** An imported chat row; [role], [status], and [changeState] are checked database values. */
data class ImportChat(
    val role: String,
    val content: String,
    val status: String,
    val changeLabel: String,
    val changeState: String,
    val sources: List<Source>,
    val createdAt: String,
)

/** An imported note; [chatMessage] is an index into the recipe's chat. */
data class ImportNote(
    val version: Long?,
    val body: String,
    val photo: ByteArray?,
    val chatMessage: Int?,
    val createdAt: String,
    val updatedAt: String,
)

/** What an import file holds: every recipe checked, or every problem found. */
sealed interface TransferRead {
    data class Recipes(val recipes: List<ImportRecipe>) : TransferRead

    data class Rejected(val errors: List<String>) : TransferRead
}

private val PrettyJson = Json(AppJson) { prettyPrint = true }

/** [recipes] as one export file, pretty-printed. */
fun encodeTransfer(recipes: List<TransferRecipe>, exportedAt: String = stamp()): String =
    PrettyJson.encodeToString(TransferFile(exportedAt = exportedAt, recipes = recipes))

/**
 * The file name an export of one recipe is offered under: the title with anything a file
 * system might refuse folded into hyphens.
 */
fun exportFileName(title: String): String {
    val safe = title.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else ' ' }
        .joinToString("")
        .splitWhitespace()
        .joinToString("-")
        .take(FILE_NAME_MAX)
        .trim('-')
    return "${safe.ifEmpty { "recipe" }}.json"
}

private const val FILE_NAME_MAX = 80

/**
 * Reads an import file: the envelope only, with no other JSON shape accepted. A malformed
 * document is one error; each bad recipe is its own. Nothing is half-read: any error
 * rejects the whole file.
 */
fun readTransfer(input: String): TransferRead {
    val root = try {
        Json.parseToJsonElement(input)
    } catch (error: SerializationException) {
        return rejected("The JSON could not be read: ${error.message}")
    }
    if (root !is JsonObject) return rejected(NOT_THIS_APP)
    val items = when (val found = recipesOf(root)) {
        is Found.Items -> found.items
        is Found.Problem -> return rejected(found.message)
    }
    if (items.isEmpty()) return rejected("The file has no recipes.")

    val recipes = ArrayList<ImportRecipe>(items.size)
    val errors = ArrayList<String>()
    items.forEachIndexed { index, item ->
        try {
            recipes += checked(AppJson.decodeFromJsonElement<TransferRecipe>(item))
        } catch (error: IllegalArgumentException) {
            // A failed decode (SerializationException) and a failed check both land here.
            errors += "Recipe ${index + 1}: ${error.message}."
        }
    }
    return if (errors.isEmpty()) TransferRead.Recipes(recipes) else TransferRead.Rejected(errors)
}

/**
 * Runs every photo of a checked file through [normalize] (the same conversion an uploaded
 * photo gets). A photo that does not convert rejects the file.
 */
suspend fun normalizePhotos(
    recipes: List<ImportRecipe>,
    normalize: suspend (ByteArray) -> ByteArray,
): TransferRead {
    val errors = ArrayList<String>()
    val converted = recipes.mapIndexed { index, recipe ->
        val number = index + 1
        val photo = recipe.photo?.let { raw ->
            convertPhoto(raw, normalize).also {
                if (it == null) errors += "Recipe $number: the photo could not be read."
            }
        }
        val notes = recipe.notes.mapIndexed { place, note ->
            val notePhoto = note.photo?.let { raw ->
                convertPhoto(raw, normalize).also {
                    if (it == null) errors += "Recipe $number: note ${place + 1}'s photo could not be read."
                }
            }
            note.copy(photo = notePhoto)
        }
        recipe.copy(photo = photo, notes = notes)
    }
    return if (errors.isEmpty()) TransferRead.Recipes(converted) else TransferRead.Rejected(errors)
}

private suspend fun convertPhoto(raw: ByteArray, normalize: suspend (ByteArray) -> ByteArray): ByteArray? =
    try {
        normalize(raw).takeIf { it.isNotEmpty() }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        null
    }

private fun rejected(message: String) = TransferRead.Rejected(listOf(message))

private sealed interface Found {
    data class Items(val items: List<JsonElement>) : Found

    data class Problem(val message: String) : Found
}

/**
 * The recipe values of the envelope, after its checks in this order: the format must name
 * this app, the version must be 1, and `recipes` must be a list.
 */
private fun recipesOf(root: JsonObject): Found {
    val format = (root["format"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (format != TRANSFER_FORMAT) return Found.Problem(NOT_THIS_APP)
    // As the web app: only the bare number 1 passes; the message shows the value as JSON.
    val version = root["version"]
    if (version !is JsonPrimitive || version.isString || version.content != "$TRANSFER_VERSION") {
        val shown = version?.toString() ?: "none"
        return Found.Problem("This file is version $shown; this app reads version $TRANSFER_VERSION.")
    }
    return when (val recipes = root["recipes"]) {
        is JsonArray -> Found.Items(recipes)
        else -> Found.Problem("The file has no \"recipes\" list.")
    }
}

private const val NOT_THIS_APP = "This is not a Recipe Repository JSON file."

/**
 * Checks and cleans one recipe for saving: the title is required, names and texts lose
 * their outer spaces, and a pin the library does not know is left out (the recipe is then
 * filed automatically). Fails with the problem's text.
 */
private fun checked(recipe: TransferRecipe): ImportRecipe {
    val title = recipe.title.trimUnicode()
    require(title.isNotEmpty()) { "the title is required" }
    val ingredients = recipe.ingredients.mapIndexed { index, ingredient ->
        val name = ingredient.name.trimUnicode()
        require(name.isNotEmpty()) { "ingredient ${index + 1} has no name" }
        SnapshotIngredient(name, ingredient.quantity.trimUnicode(), ingredient.unit.trimUnicode(), ingredient.optional)
    }
    val steps = recipe.steps.mapIndexed { index, step ->
        val text = step.text.trimUnicode()
        require(text.isNotEmpty()) { "step ${index + 1} has no text" }
        SnapshotStep(text, step.ingredients.map { it.trimUnicode() }.filter { it.isNotEmpty() })
    }
    val seen = HashSet<String>()
    val sources = recipe.sources.mapIndexedNotNull { index, source ->
        val url = source.url.trimUnicode()
        require(isWebLink(url)) { "source ${index + 1} is not a web link" }
        if (seen.add(url)) Source(source.title.trimUnicode(), url) else null
    }
    val photo = recipe.photo?.let { decodePhoto(it) ?: throw IllegalArgumentException("the photo could not be read") }
    val versions = checkedVersions(recipe.versions)
    val chat = checkedChat(recipe.chat)
    // The "Imported from JSON" version goes on top of the imported ones.
    val newestVersion = (versions.lastOrNull()?.version ?: 0L) + 1
    val notes = checkedNotes(recipe.notes, newestVersion, chat.size)
    val servings = nonNegative(recipe.servings, "servings")
    return ImportRecipe(
        title = title,
        plateName = cleanPlateName(recipe.plateName),
        description = recipe.description.trimUnicode(),
        servings = servings,
        servingChoices = servingChoices(servings, recipe.servingChoices),
        prepMinutes = nonNegative(recipe.prepMinutes, "prep time"),
        cookMinutes = nonNegative(recipe.cookMinutes, "cook time"),
        folder = Shelf.Folders.pinnable(recipe.folder.trimUnicode())?.slug.orEmpty(),
        cuisine = Shelf.Cuisines.pinnable(recipe.cuisine.trimUnicode())?.slug.orEmpty(),
        ingredients = ingredients,
        steps = steps,
        sources = sources,
        photo = photo,
        versions = versions,
        chat = chat,
        notes = notes,
    )
}

private fun checkedVersions(versions: List<TransferVersion>): List<ImportVersion> {
    var previous = 0L
    return versions.mapIndexed { index, entry ->
        require(entry.version >= 1) { "saved version ${index + 1} must be numbered 1 or more" }
        require(index == 0 || entry.version > previous) {
            "saved versions must be in ascending order, and version ${entry.version} is not"
        }
        previous = entry.version
        val snapshot = runCatching { AppJson.decodeFromJsonElement<RecipeSnapshot>(entry.snapshot) }
            .getOrNull()
            ?.takeIf { it.schemaVersion == 1 }
        requireNotNull(snapshot) { "version ${entry.version} has a snapshot that could not be read" }
        val createdAt = requireNotNull(timestamp(entry.createdAt)) { "version ${entry.version} has no valid date" }
        ImportVersion(entry.version, entry.label.trimUnicode(), createdAt, snapshot)
    }
}

private val CHAT_ROLES = setOf("user", "assistant", "change")
private val CHAT_STATUSES = setOf("done", "failed", "needs_settings")
private val CHANGE_STATES = setOf("", "applied", "discarded", "failed")

private fun checkedChat(chat: List<TransferChat>): List<ImportChat> =
    chat.mapIndexed { index, message ->
        val place = index + 1
        require(message.role in CHAT_ROLES) { "chat message $place has an unknown role" }
        require(message.status in CHAT_STATUSES) { "chat message $place has an unknown status" }
        require(message.changeState in CHANGE_STATES) { "chat message $place has an unknown change state" }
        val sources = message.sources.map { source ->
            val url = source.url.trimUnicode()
            require(isWebLink(url)) { "chat message $place has a source that is not a web link" }
            Source(source.title.trimUnicode(), url)
        }
        val createdAt = requireNotNull(timestamp(message.createdAt)) { "chat message $place has no valid date" }
        ImportChat(
            role = message.role,
            content = message.content,
            status = message.status,
            changeLabel = message.changeLabel.trimUnicode(),
            changeState = message.changeState,
            sources = sources,
            createdAt = createdAt,
        )
    }

private fun checkedNotes(notes: List<TransferNote>, newestVersion: Long, chatSize: Int): List<ImportNote> =
    notes.mapIndexed { index, note ->
        val place = index + 1
        val body = note.body.trimUnicode().replace("\r\n", "\n")
        val photo = note.photo?.let {
            requireNotNull(decodePhoto(it)) { "note $place's photo could not be read" }
        }
        require(body.isNotEmpty() || photo != null) { "note $place has no text and no photo" }
        require(note.version == null || note.version in 1..newestVersion) {
            "note $place is about a version the recipe will not have"
        }
        require(note.chatMessage == null || note.chatMessage in 0 until chatSize.toLong()) {
            "note $place points at a chat message that is not there"
        }
        val createdAt = requireNotNull(timestamp(note.createdAt)) { "note $place has no valid date" }
        val updatedAt = requireNotNull(timestamp(note.updatedAt)) { "note $place has no valid date" }
        ImportNote(note.version, body, photo, note.chatMessage?.toInt(), createdAt, updatedAt)
    }

/** Standard base64 (line breaks tolerated) as bytes; null when it is not base64 or holds nothing. */
private fun decodePhoto(text: String): ByteArray? =
    try {
        Base64.getDecoder().decode(text.filterNot { it.isWhitespace() }).takeIf { it.isNotEmpty() }
    } catch (error: IllegalArgumentException) {
        null
    }

/** An RFC 3339 timestamp in the app's stored form, or null when it does not parse. */
private fun timestamp(text: String): String? =
    try {
        stamp(OffsetDateTime.parse(text.trim()).toInstant())
    } catch (error: java.time.DateTimeException) {
        null
    }

/** A source opens in a browser, so only `http` and `https` links are kept. */
private fun isWebLink(url: String): Boolean = url.startsWith("http://") || url.startsWith("https://")

private fun nonNegative(value: Long?, field: String): Long? {
    require(value == null || value >= 0) { "$field cannot be negative" }
    return value
}
