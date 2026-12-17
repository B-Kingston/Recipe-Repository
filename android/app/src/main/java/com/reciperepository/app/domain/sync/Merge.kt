package com.reciperepository.app.domain.sync

import com.reciperepository.app.domain.RecipeSnapshot
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The pure conflict merge rules from sync/SCHEMA.md. A document copy is a
 * tombstone or a JSON body; nothing here touches Room, files, or the network.
 */
data class DocState(val deleted: Boolean, val body: JsonObject?) {
    companion object {
        val Tombstone = DocState(deleted = true, body = null)
    }
}

fun JsonObject.requiredString(name: String): String =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: throw IllegalArgumentException("missing string field $name")

fun JsonObject.optionalString(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

fun sameDoc(a: DocState?, b: DocState?): Boolean {
    if (a == null || b == null) return a == b
    if (a.deleted != b.deleted) return false
    return a.deleted || a.body == b.body
}

private fun newer(a: String, b: String): Int {
    val first = runCatching { OffsetDateTime.parse(a).toInstant() }.getOrNull()
    val second = runCatching { OffsetDateTime.parse(b).toInstant() }.getOrNull()
    return when {
        first != null && second != null -> first.compareTo(second)
        else -> a.compareTo(b)
    }
}

/** The recipe body's updatedAt; ties go to remote, so remote wins when equal. */
private fun remoteUpdatedAtAtLeast(localBody: JsonObject, remoteBody: JsonObject): Boolean {
    val local = localBody.optionalString("updatedAt").orEmpty()
    val remote = remoteBody.optionalString("updatedAt").orEmpty()
    return newer(remote, local) >= 0
}

data class RecipeMergeResult(
    val winner: DocState,
    /** A version body without a document id, when the losing recipe is kept in history. */
    val extraVersion: JsonObject?,
    val pushLocal: Boolean,
)

/**
 * Recipe merge (SCHEMA.md "Merge"). [nextVersion] must be above every version
 * number known for the recipe, and [now] stamps an extra version's createdAt.
 */
fun mergeRecipe(
    local: DocState?,
    remote: DocState,
    localChanged: Boolean,
    recipeId: String,
    nextVersion: Long,
    now: String,
): RecipeMergeResult {
    if (!localChanged || local == null) {
        return RecipeMergeResult(remote, extraVersion = null, pushLocal = false)
    }
    if (local.deleted && remote.deleted) {
        return RecipeMergeResult(remote, extraVersion = null, pushLocal = false)
    }
    // The edit beats a tombstone, whichever side holds it.
    if (local.deleted && !remote.deleted) {
        return RecipeMergeResult(remote, extraVersion = null, pushLocal = false)
    }
    if (!local.deleted && remote.deleted) {
        return RecipeMergeResult(local, extraVersion = null, pushLocal = true)
    }
    val localBody = local.body ?: throw IllegalArgumentException("local recipe has no body")
    val remoteBody = remote.body ?: throw IllegalArgumentException("remote recipe has no body")
    if (localBody == remoteBody) {
        return RecipeMergeResult(remote, extraVersion = null, pushLocal = false)
    }
    return if (remoteUpdatedAtAtLeast(localBody, remoteBody)) {
        val extra = versionOfLosingRecipe(localBody, recipeId, nextVersion, now)
        RecipeMergeResult(remote, extra, pushLocal = false)
    } else {
        val extra = versionOfLosingRecipe(remoteBody, recipeId, nextVersion, now)
        RecipeMergeResult(local, extra, pushLocal = true)
    }
}

private fun versionOfLosingRecipe(
    body: JsonObject,
    recipeId: String,
    number: Long,
    now: String,
): JsonObject {
    val recipe = SyncJson.decodeFromJsonElement<RecipeDoc>(body)
    val snapshot = recipeSnapshotOf(recipe)
    return buildJsonObject {
        put("recipeId", recipeId)
        put("number", number)
        put("label", "From another device")
        put("snapshot", SyncJson.encodeToJsonElement<RecipeSnapshot>(snapshot))
        put("createdAt", now)
    }
}

data class DocMergeResult(val winner: DocState, val pushLocal: Boolean)

/** Note merge: newer updatedAt wins (ties remote); an edit beats a tombstone. */
fun mergeNote(local: DocState?, remote: DocState, localChanged: Boolean): DocMergeResult {
    if (!localChanged || local == null) return DocMergeResult(remote, pushLocal = false)
    if (local.deleted && remote.deleted) return DocMergeResult(remote, pushLocal = false)
    if (local.deleted && !remote.deleted) return DocMergeResult(remote, pushLocal = false)
    if (!local.deleted && remote.deleted) return DocMergeResult(local, pushLocal = true)
    val localBody = local.body ?: return DocMergeResult(local, pushLocal = true)
    val remoteBody = remote.body ?: return DocMergeResult(remote, pushLocal = false)
    if (localBody == remoteBody) return DocMergeResult(remote, pushLocal = false)
    val localAt = localBody.optionalString("updatedAt").orEmpty()
    val remoteAt = remoteBody.optionalString("updatedAt").orEmpty()
    return if (newer(remoteAt, localAt) >= 0) {
        DocMergeResult(remote, pushLocal = false)
    } else {
        DocMergeResult(local, pushLocal = true)
    }
}

private fun changeStateRank(state: String): Int = when (state) {
    "" -> 0
    "failed" -> 1
    "ready" -> 2
    "applied", "discarded" -> 3
    else -> 0
}

/** Chat merge: take remote except the higher changeState (remote on an applied/discarded tie). */
fun mergeChat(local: DocState?, remote: DocState, localChanged: Boolean): DocMergeResult {
    if (!localChanged || local == null) return DocMergeResult(remote, pushLocal = false)
    if (remote.deleted) return DocMergeResult(remote, pushLocal = false)
    if (local.deleted) return DocMergeResult(local, pushLocal = true)
    val localBody = local.body ?: return DocMergeResult(remote, pushLocal = false)
    val remoteBody = remote.body ?: return DocMergeResult(remote, pushLocal = false)
    val localState = localBody.optionalString("changeState").orEmpty()
    val remoteState = remoteBody.optionalString("changeState").orEmpty()
    if (changeStateRank(localState) > changeStateRank(remoteState)) {
        return DocMergeResult(
            DocState(deleted = false, body = JsonObject(remoteBody + ("changeState" to JsonPrimitive(localState)))),
            pushLocal = true,
        )
    }
    return DocMergeResult(remote, pushLocal = false)
}

/** Version conflict by document id: deletions win; otherwise the hub copy stays put. */
fun mergeVersion(local: DocState?, remote: DocState, localChanged: Boolean): DocMergeResult {
    if (!localChanged || local == null) return DocMergeResult(remote, pushLocal = false)
    if (remote.deleted) return DocMergeResult(remote, pushLocal = false)
    if (local.deleted) return DocMergeResult(local, pushLocal = true)
    return DocMergeResult(remote, pushLocal = false)
}

/** One local version as the clash planner reads it. */
data class VersionRef(
    val id: String,
    val number: Long,
    val createdAt: String,
    val body: JsonObject,
)

data class NoteVersionRef(val id: String, val version: Long?)

data class NoteVersionUpdate(val id: String, val version: Long)

data class VersionRenumber(
    val id: String,
    val oldNumber: Long,
    val newNumber: Long,
    /** The version body with its number updated. */
    val body: JsonObject,
)

data class VersionClashPlan(
    val renumbered: List<VersionRenumber>,
    val noteUpdates: List<NoteVersionUpdate>,
)

/**
 * Version number clash: local-only versions whose number collides with an
 * incoming hub version get numbers above [maxNumber], in createdAt order. Local
 * notes pointing at the old numbers move with their version.
 */
fun planVersionClash(
    localVersions: List<VersionRef>,
    incomingNumbers: Set<Long>,
    maxNumber: Long,
    notes: List<NoteVersionRef>,
): VersionClashPlan {
    val colliding = localVersions
        .filter { it.number in incomingNumbers }
        .sortedWith(compareBy<VersionRef>({ it.createdAt }, { it.id }))
    if (colliding.isEmpty()) return VersionClashPlan(emptyList(), emptyList())
    var next = maxNumber
    val renumbered = colliding.map { version ->
        next += 1
        VersionRenumber(
            id = version.id,
            oldNumber = version.number,
            newNumber = next,
            body = JsonObject(version.body + ("number" to JsonPrimitive(next))),
        )
    }
    val moved = renumbered.associate { it.oldNumber to it.newNumber }
    val noteUpdates = notes.mapNotNull { note ->
        val old = note.version ?: return@mapNotNull null
        moved[old]?.let { new -> NoteVersionUpdate(note.id, new) }
    }
    return VersionClashPlan(renumbered, noteUpdates)
}

/** Decodes a fixture body element into a document copy. */
fun docStateOf(element: JsonElement?, deleted: Boolean = false): DocState? {
    if (element == null) return null
    val text = element.toString()
    if (text == "null") return null
    val obj = element.jsonObject
    val isDeleted = deleted || obj["deleted"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() == true
    if (isDeleted) return DocState.Tombstone
    val body = obj["body"]
    if (body == null || body.toString() == "null") {
        // A fixture may pass a bare body (without an envelope) as well.
        return DocState(deleted = false, body = obj)
    }
    return DocState(deleted = false, body = body.jsonObject)
}

/** Parses a version fixture body into VersionRef for the clash planner. */
fun versionRefOf(id: String, body: JsonObject): VersionRef {
    val number = (body["number"] as? JsonPrimitive)?.content?.toLongOrNull()
        ?: throw IllegalArgumentException("version body has no number")
    val createdAt = body.optionalString("createdAt").orEmpty()
    return VersionRef(id, number, createdAt, body)
}
