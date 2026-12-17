package com.reciperepository.app.sync

import com.reciperepository.app.domain.sync.SyncKind
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

enum class HubKind(val wire: String) {
    Server("server"),
    Cloud("cloud");

    companion object {
        fun parse(value: String): HubKind? = entries.firstOrNull { it.wire == value }
    }
}

/** One document envelope on the wire, with its body already encrypted/decrypted by SyncClient. */
data class WireDoc(
    val id: String,
    val kind: SyncKind,
    val rev: Long = 0,
    val baseRev: Long? = null,
    val deleted: Boolean = false,
    val blobs: List<String> = emptyList(),
    val body: JsonObject? = null,
)

data class AccountInfo(
    val devices: Int,
    val hasPassphrase: Boolean,
    val notice: String?,
)

data class DeviceInfo(
    val id: String,
    val name: String,
    val createdAt: String,
    val lastSeenAt: String,
    val current: Boolean,
)

data class ChangesPage(
    val docs: List<WireDoc>,
    val next: Long,
    val more: Boolean,
    val reset: Boolean,
)

data class PushResult(
    val revs: Map<String, Long>,
    val next: Long,
)

data class AuthVerify(
    val token: String,
    val isNew: Boolean,
)

data class WrappedKey(
    val alg: String,
    val salt: String,
    val m: Int,
    val t: Int,
    val p: Int,
    val nonce: String,
    val ct: String,
)

sealed class SyncException(message: String) : Exception(message) {

    /** A non-2xx response with the hub's JSON error code, when it sent one. */
    class Http(val status: Int, val code: String?, override val message: String) : SyncException(message)

    /** A network failure; the library is untouched and the status shows Offline. */
    class Network(cause: Throwable) : SyncException("Offline")

    /** 409: the hub returned the conflicting copies. */
    class Conflict(val conflicts: List<WireDoc>) : SyncException("Sync conflict")

    /** 422: the hub is missing blobs referenced by the push. */
    class MissingBlobs(val blobs: List<String>) : SyncException("Missing blobs")

    /** A document body failed validation or could not be decoded; it is skipped and reported. */
    class BadDocument(val docId: String, reason: String) : SyncException("$docId: $reason")
}

/** A plain string element, used only for guard rails on parsed JSON. */
internal fun JsonElement?.asObjectOrNull(): JsonObject? = this as? JsonObject
