package com.reciperepository.app.sync

import com.reciperepository.app.domain.sync.SyncJson
import com.reciperepository.app.domain.sync.SyncKind
import kotlinx.serialization.encodeToString
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * The /v1 sync protocol on OkHttp, serving both hubs. All JSON and envelope
 * encryption/decryption happens here; callers see decoded WireDoc bodies.
 * Redirects are disabled so a request never leaves the hub the user entered.
 */
class SyncClient(
    http: OkHttpClient,
    baseUrl: String,
    val hub: HubKind,
    private val token: String? = null,
    private val libraryKey: ByteArray? = null,
) {
    private val root = baseUrl.trim().trimEnd('/')
    private val client: OkHttpClient = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun url(path: String): String = root + path

    private fun requireBaseUrl() {
        require(root.startsWith("https://") || root.startsWith("http://")) {
            "Sync server address must start with http:// or https://"
        }
    }

    private fun request(path: String, method: String = "GET", body: RequestBody? = null, auth: Boolean = true): Request {
        requireBaseUrl()
        val builder = Request.Builder().url(url(path))
        if (auth) {
            val bearer = token ?: throw SyncException.Http(401, "unauthorized", "Sync is not linked.")
            builder.header("Authorization", "Bearer $bearer")
        }
        when (method) {
            "GET" -> builder.get()
            "HEAD" -> builder.head()
            "DELETE" -> builder.delete()
            "PUT" -> builder.put(body ?: ByteArray(0).toRequestBody())
            "POST" -> builder.post(body ?: JsonObject(emptyMap()).toString().toRequestBody(JSON))
            else -> error("unsupported method $method")
        }
        return builder.build()
    }

    private data class Reply(val status: Int, val bytes: ByteArray)

    private suspend fun execute(request: Request): Reply = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).execute().use { response: Response ->
                Reply(response.code, response.body.bytes())
            }
        } catch (e: IOException) {
            throw SyncException.Network(e)
        }
    }

    private fun replyText(reply: Reply): String = String(reply.bytes, Charsets.UTF_8)

    private fun parseError(reply: Reply): Pair<String?, String?> {
        val text = replyText(reply)
        val obj = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        val code = obj?.get("code")?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        val message = obj?.get("message")?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        return code to message
    }

    private fun defaultMessage(status: Int, code: String?): String = when {
        status == 413 || code == "quota" -> "Cloud storage is full"
        status == 429 || code == "rate_limited" -> "Sync paused until tomorrow"
        status == 410 || code == "account_deleted" -> "Your cloud account was deleted. Recipes on this device are kept."
        status == 401 || code == "unauthorized" -> "Sync was signed out. Recipes on this device are kept."
        status == 403 && code == "insecure_transport" -> "This sync server needs HTTPS."
        else -> "Sync failed ($status)."
    }

    private fun fail(reply: Reply): Nothing {
        val (code, message) = parseError(reply)
        throw SyncException.Http(
            reply.status,
            code,
            message?.takeIf { it.isNotBlank() } ?: defaultMessage(reply.status, code),
        )
    }

    private fun ensureOk(reply: Reply) {
        if (reply.status !in 200..299) fail(reply)
    }

    private fun jsonObject(reply: Reply): JsonObject {
        ensureOk(reply)
        val element = runCatching { Json.parseToJsonElement(replyText(reply)) }.getOrNull()
        return element as? JsonObject ?: throw SyncException.Http(reply.status, null, "Sync server sent an invalid reply.")
    }

    private fun bodyOf(obj: JsonObject): RequestBody =
        SyncJson.encodeToString(JsonElement.serializer(), obj).toByteArray(Charsets.UTF_8)
            .toRequestBody(JSON)

    private fun updateAuthPath(id: String): String = "/v1/devices/${URLEncoder.encode(id, "UTF-8").replace("+", "%20")}"
    private fun blobPath(id: String): String = "/v1/blobs/$id"

    // ---- linking ----

    suspend fun pair(code: String, deviceName: String): String {
        val body = buildJsonObject {
            put("code", code)
            put("deviceName", deviceName)
        }
        val reply = execute(request("/v1/pair", "POST", bodyOf(body), auth = false))
        return jsonObject(reply).requiredString("token")
    }

    suspend fun login(username: String, password: String, deviceName: String): String {
        val body = buildJsonObject {
            put("username", username)
            put("password", password)
            put("deviceName", deviceName)
        }
        val reply = execute(request("/v1/login", "POST", bodyOf(body), auth = false))
        return jsonObject(reply).requiredString("token")
    }

    suspend fun authStart(email: String) {
        val body = buildJsonObject { put("email", email) }
        ensureOk(execute(request("/v1/auth/start", "POST", bodyOf(body), auth = false)))
    }

    suspend fun authVerify(email: String, code: String, deviceName: String): AuthVerify {
        val body = buildJsonObject {
            put("email", email)
            put("code", code)
            put("deviceName", deviceName)
        }
        val json = jsonObject(execute(request("/v1/auth/verify", "POST", bodyOf(body), auth = false)))
        return AuthVerify(
            token = json.requiredString("token"),
            isNew = json.bool("isNew") ?: false,
        )
    }

    // ---- account, keys, devices ----

    suspend fun account(): AccountInfo {
        val json = jsonObject(execute(request("/v1/account")))
        return AccountInfo(
            devices = json.long("devices")?.toInt() ?: 0,
            hasPassphrase = json.bool("hasPassphrase") ?: false,
            notice = json.str("notice"),
        )
    }

    suspend fun deleteAccount() {
        ensureOk(execute(request("/v1/account", "DELETE")))
    }

    suspend fun getKey(): WrappedKey? {
        val json = jsonObject(execute(request("/v1/key")))
        val wrapped = json["wrapped"] as? JsonObject ?: return null
        return WrappedKey(
            alg = wrapped.requiredString("alg"),
            salt = wrapped.requiredString("salt"),
            m = wrapped.long("m")?.toInt() ?: 0,
            t = wrapped.long("t")?.toInt() ?: 0,
            p = wrapped.long("p")?.toInt() ?: 0,
            nonce = wrapped.requiredString("nonce"),
            ct = wrapped.requiredString("ct"),
        )
    }

    suspend fun putKey(wrapped: WrappedKey?) {
        val body = buildJsonObject {
            if (wrapped == null) {
                put("wrapped", JsonNull)
            } else {
                put("wrapped", buildJsonObject {
                    put("alg", wrapped.alg)
                    put("salt", wrapped.salt)
                    put("m", wrapped.m)
                    put("t", wrapped.t)
                    put("p", wrapped.p)
                    put("nonce", wrapped.nonce)
                    put("ct", wrapped.ct)
                })
            }
        }
        ensureOk(execute(request("/v1/key", "PUT", bodyOf(body))))
    }

    suspend fun devices(): List<DeviceInfo> {
        val json = jsonObject(execute(request("/v1/devices")))
        return (json["devices"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { device ->
            DeviceInfo(
                id = device.requiredString("id"),
                name = device.str("name").orEmpty(),
                createdAt = device.str("createdAt").orEmpty(),
                lastSeenAt = device.str("lastSeenAt").orEmpty(),
                current = device.bool("current") ?: false,
            )
        }
    }

    suspend fun deleteDevice(id: String) {
        ensureOk(execute(request(updateAuthPath(id), "DELETE")))
    }

    suspend fun deleteThisDevice() {
        ensureOk(execute(request("/v1/device", "DELETE")))
    }

    // ---- changes / push ----

    suspend fun changes(since: Long, limit: Int = 500): ChangesPage {
        val reply = execute(request("/v1/changes?since=$since&limit=${limit.coerceIn(1, 500)}"))
        val json = jsonObject(reply)
        val reset = json.bool("reset") ?: false
        // A reset response may still carry docs; they are ignored before restarting from since=0.
        val docs = if (reset) {
            emptyList()
        } else {
            (json["docs"] as? JsonArray).orEmpty().mapIndexed { index, element ->
                envelope(element, "changes doc ${index + 1}")
            }
        }
        return ChangesPage(
            docs = docs,
            next = json.long("next") ?: since,
            more = json.bool("more") ?: false,
            reset = reset,
        )
    }

    suspend fun push(docs: List<WireDoc>): PushResult {
        require(docs.size <= 100) { "push batch exceeds 100 docs" }
        val body = buildJsonObject {
            put("docs", buildJsonArray {
                docs.forEach { add(pushEnvelope(it)) }
            })
        }
        val reply = execute(request("/v1/push", "POST", bodyOf(body)))
        if (reply.status == 409) {
            val json = runCatching { Json.parseToJsonElement(replyText(reply)) as? JsonObject }.getOrNull()
            val conflicts = (json?.get("conflicts") as? JsonArray).orEmpty().mapIndexed { index, element ->
                envelope(element, "conflict ${index + 1}")
            }
            throw SyncException.Conflict(conflicts)
        }
        if (reply.status == 422) {
            val json = runCatching { Json.parseToJsonElement(replyText(reply)) as? JsonObject }.getOrNull()
            val blobs = (json?.get("blobs") as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
            }
            throw SyncException.MissingBlobs(blobs)
        }
        val json = jsonObject(reply)
        val revs = HashMap<String, Long>()
        (json["revs"] as? JsonObject)?.forEach { (id, value) ->
            val number = (value as? JsonPrimitive)?.content?.toLongOrNull()
            if (number != null) revs[id] = number
        }
        return PushResult(revs, json.long("next") ?: 0)
    }

    private fun pushEnvelope(doc: WireDoc): JsonObject = buildJsonObject {
        put("id", doc.id)
        put("kind", doc.kind.wire)
        put("baseRev", doc.baseRev ?: 0)
        put("deleted", doc.deleted)
        put("blobs", buildJsonArray { doc.blobs.forEach { add(JsonPrimitive(it)) } })
        when {
            doc.deleted -> put("body", JsonNull)
            hub == HubKind.Server -> put("body", doc.body ?: JsonObject(emptyMap()))
            else -> {
                val key = libraryKey ?: throw SyncException.Http(401, "missing_key", "The cloud library key is missing.")
                val json = SyncJson.encodeToString(JsonObject.serializer(), doc.body ?: JsonObject(emptyMap()))
                put("body", SyncCrypto.sealDocumentBody(key, doc.id, doc.kind.wire, json.toByteArray(Charsets.UTF_8)))
            }
        }
    }

    private fun envelope(element: JsonElement, label: String): WireDoc {
        val obj = element as? JsonObject
            ?: throw SyncException.Http(200, null, "Sync server sent an invalid $label.")
        val id = obj.requiredString("id")
        val kindText = obj.requiredString("kind")
        val kind = SyncKind.parse(kindText)
            ?: throw SyncException.BadDocument(id, "unknown document kind $kindText")
        val deleted = obj.bool("deleted") ?: false
        val blobs = (obj["blobs"] as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
        }
        val body: JsonObject? = if (deleted) {
            null
        } else {
            decodeBody(id, kind, obj["body"])
        }
        return WireDoc(
            id = id,
            kind = kind,
            rev = obj.long("rev") ?: 0,
            deleted = deleted,
            blobs = blobs,
            body = body,
        )
    }

    private fun decodeBody(docId: String, kind: SyncKind, element: JsonElement?): JsonObject? {
        if (element == null || element is JsonNull) return null
        return when (hub) {
            HubKind.Server -> element as? JsonObject
                ?: throw SyncException.BadDocument(docId, "server body is not a JSON object")
            HubKind.Cloud -> {
                val encoded = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw SyncException.BadDocument(docId, "cloud body is not an encrypted string")
                val key = libraryKey ?: throw SyncException.Http(401, "missing_key", "The cloud library key is missing.")
                val json = try {
                    String(SyncCrypto.openDocumentBody(key, docId, kind.wire, encoded), Charsets.UTF_8)
                } catch (e: Exception) {
                    throw SyncException.BadDocument(docId, "body could not be decrypted: ${e.message}")
                }
                runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull()
                    ?: throw SyncException.BadDocument(docId, "decrypted body is not a JSON object")
            }
        }
    }

    // ---- blobs ----

    suspend fun headBlob(id: String): Boolean {
        val reply = execute(request(blobPath(id), "HEAD"))
        return when (reply.status) {
            200, 204 -> true
            404 -> false
            else -> fail(reply)
        }
    }

    suspend fun putBlob(id: String, jpeg: ByteArray) {
        val (bytes, type) = when (hub) {
            HubKind.Server -> jpeg to JPEG
            HubKind.Cloud -> {
                val key = libraryKey ?: throw SyncException.Http(401, "missing_key", "The cloud library key is missing.")
                SyncCrypto.sealBlob(key, id, jpeg) to OCTET
            }
        }
        ensureOk(execute(request(blobPath(id), "PUT", bytes.toRequestBody(type))))
    }

    suspend fun getBlob(id: String): ByteArray? {
        val reply = execute(request(blobPath(id)))
        if (reply.status == 404) return null
        ensureOk(reply)
        return when (hub) {
            HubKind.Server -> reply.bytes
            HubKind.Cloud -> {
                val key = libraryKey ?: throw SyncException.Http(401, "missing_key", "The cloud library key is missing.")
                try {
                    SyncCrypto.openBlob(key, id, reply.bytes)
                } catch (e: Exception) {
                    throw SyncException.BadDocument(id, "blob could not be decrypted: ${e.message}")
                }
            }
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()
        private val JPEG = "image/jpeg".toMediaType()
        private val OCTET = "application/octet-stream".toMediaType()
    }
}

internal fun JsonObject.requiredString(name: String): String =
    str(name) ?: throw IllegalArgumentException("missing string field $name")

internal fun JsonObject.str(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.long(name: String): Long? =
    (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

internal fun JsonObject.bool(name: String): Boolean? =
    (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()
