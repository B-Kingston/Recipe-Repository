package com.reciperepository.app.sync

import com.reciperepository.app.domain.sync.SyncJson
import com.reciperepository.app.domain.sync.SyncKind
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.encodeToString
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
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer

/** An in-memory hub for engine and client tests, speaking the sync/v1 wire protocol. */
class FakeSyncHub(
    val cloud: Boolean = false,
    val cloudKey: ByteArray? = null,
) {
    data class FakeDoc(
        val id: String,
        val kind: String,
        var rev: Long,
        var deleted: Boolean,
        var blobs: List<String>,
        var body: JsonElement?,
    )

    data class FakeDevice(
        val id: String,
        var name: String,
        val createdAt: String = "2026-12-01T00:00:00Z",
        var lastSeenAt: String = "2026-12-17T00:00:00Z",
    )

    data class SeenRequest(val method: String, val path: String, val body: ByteArray?)

    val server = MockWebServer()
    val baseUrl: String get() = server.url("/").toString().trimEnd('/')

    private val lock = Any()
    val docs = LinkedHashMap<String, FakeDoc>()
    val blobs = LinkedHashMap<String, ByteArray>()
    val requests = ArrayList<SeenRequest>()
    val devices = ArrayList<FakeDevice>().apply { add(FakeDevice("this-device", "Test phone")) }
    var currentDeviceId = "this-device"
    var token: String = "test-token"
    var revCounter: Long = 0
    var accountDeleted = false
    var forceUnauthorized = false
    var wrappedKey: JsonElement? = null
    var forceResetOnce = false
    var pairCode = "1234"
    var pairRateLimited = false
    var alwaysConflict: FakeDoc? = null
    private val nextPair = AtomicInteger(1)
    val accountDeleteCalls = AtomicInteger(0)
    val deviceDeleteCalls = AtomicInteger(0)

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = handle(request)
        }
        server.start()
    }

    fun shutdown() {
        server.shutdown()
    }

    fun resetRequests() = synchronized(lock) { requests.clear() }

    fun putRemoteDoc(
        id: String,
        kind: SyncKind,
        body: JsonObject?,
        deleted: Boolean = false,
        blobs: List<String> = emptyList(),
    ): Long = synchronized(lock) {
        val rev = ++revCounter
        val stored: JsonElement? = when {
            deleted || body == null -> null
            cloud && cloudKey != null -> JsonPrimitive(
                SyncCrypto.sealDocumentBody(cloudKey, id, kind.wire, body.toString().toByteArray(Charsets.UTF_8)),
            )
            else -> body
        }
        docs[id] = FakeDoc(id, kind.wire, rev, deleted, if (deleted) emptyList() else blobs, stored)
        rev
    }

    fun putRemoteBlob(id: String, jpeg: ByteArray) = synchronized(lock) {
        val stored = if (cloud && cloudKey != null) SyncCrypto.sealBlob(cloudKey, id, jpeg) else jpeg
        blobs[id] = stored
    }

    fun updateRemoteDoc(id: String, body: JsonObject, revBump: Long = 1): Long = synchronized(lock) {
        val doc = docs[id] ?: error("no remote doc $id")
        revCounter = maxOf(revCounter + 1, doc.rev + revBump)
        doc.rev = revCounter
        doc.body = if (cloud && cloudKey != null) {
            JsonPrimitive(SyncCrypto.sealDocumentBody(cloudKey, id, doc.kind, body.toString().toByteArray(Charsets.UTF_8)))
        } else {
            body
        }
        doc.deleted = false
        doc.rev
    }

    fun plainBody(id: String): JsonObject? = synchronized(lock) {
        val doc = docs[id] ?: return null
        if (doc.deleted) return null
        val body = doc.body ?: return null
        if (cloud && cloudKey != null) {
            val encrypted = (body as JsonPrimitive).content
            val text = String(SyncCrypto.openDocumentBody(cloudKey, id, doc.kind, encrypted), Charsets.UTF_8)
            Json.parseToJsonElement(text).jsonObject
        } else {
            body as JsonObject
        }
    }

    private fun handle(request: RecordedRequest): MockResponse = synchronized(lock) {
        val method = request.method.orEmpty()
        val path = request.path.orEmpty().substringBefore('?')
        val query = request.path.orEmpty().substringAfter('?', "")
        val bodyBytes = request.body.readByteArray()
        requests += SeenRequest(method, request.path.orEmpty(), bodyBytes)

        if (path == "/v1/pair" || path == "/v1/login" || path == "/v1/auth/start" || path == "/v1/auth/verify") {
            return handleAuth(method, path, bodyBytes)
        }
        if (forceUnauthorized) return error(401, "unauthorized", "Unauthorized")
        if (accountDeleted) return error(410, "account_deleted", "Account deleted")
        val auth = if (cloud) "Bearer $token" else "Bearer $token"
        if (request.getHeader("Authorization") != auth) return error(401, "unauthorized", "Unauthorized")

        return when {
            method == "GET" && path == "/v1/account" -> json(
                buildJsonObject {
                    put("devices", devices.size)
                    put("hasPassphrase", if (cloud) wrappedKey != null else true)
                    put("notice", JsonNull)
                },
            )
            method == "DELETE" && path == "/v1/account" -> {
                accountDeleteCalls.incrementAndGet()
                accountDeleted = true
                docs.clear()
                blobs.clear()
                devices.clear()
                wrappedKey = null
                json(buildJsonObject { })
            }
            method == "GET" && path == "/v1/key" -> json(buildJsonObject {
                put("wrapped", wrappedKey ?: JsonNull)
            })
            method == "PUT" && path == "/v1/key" -> {
                val root = Json.parseToJsonElement(String(bodyBytes, Charsets.UTF_8)).jsonObject
                wrappedKey = root["wrapped"]?.takeIf { it !is JsonNull }
                json(buildJsonObject { })
            }
            method == "GET" && path == "/v1/devices" -> json(buildJsonObject {
                put("devices", buildJsonArray {
                    devices.forEach { device ->
                        add(buildJsonObject {
                            put("id", device.id)
                            put("name", device.name)
                            put("createdAt", device.createdAt)
                            put("lastSeenAt", device.lastSeenAt)
                            put("current", device.id == currentDeviceId)
                        })
                    }
                })
            })
            method == "DELETE" && path == "/v1/device" -> {
                deviceDeleteCalls.incrementAndGet()
                json(buildJsonObject { })
            }
            method == "DELETE" && path.startsWith("/v1/devices/") -> {
                val id = path.removePrefix("/v1/devices/")
                devices.removeAll { it.id == id }
                json(buildJsonObject { })
            }
            method == "GET" && path == "/v1/changes" -> handleChanges(query)
            method == "POST" && path == "/v1/push" -> handlePush(bodyBytes)
            path.startsWith("/v1/blobs/") -> handleBlob(method, path.removePrefix("/v1/blobs/"), bodyBytes)
            else -> error(404, "not_found", "Not found")
        }
    }

    private fun handleAuth(method: String, path: String, bodyBytes: ByteArray): MockResponse {
        if (method != "POST") return error(405, "method", "Not allowed")
        val body = runCatching { Json.parseToJsonElement(String(bodyBytes, Charsets.UTF_8)).jsonObject }
            .getOrNull() ?: return error(400, "bad_request", "Bad JSON")
        return when (path) {
            "/v1/pair" -> {
                if (pairRateLimited) {
                    error(429, "rate_limited", "Too many tries.")
                } else if (body["code"]?.jsonPrimitive?.content != pairCode) {
                    error(401, "bad_code", "That pairing code is no longer valid.")
                } else {
                    token = "token-${nextPair.getAndIncrement()}"
                    devices += FakeDevice(currentDeviceId, body["deviceName"]?.jsonPrimitive?.content ?: "Android")
                    json(buildJsonObject { put("token", token) })
                }
            }
            "/v1/login" -> {
                val username = body["username"]?.jsonPrimitive?.content
                val password = body["password"]?.jsonPrimitive?.content
                if (username.isNullOrEmpty() || password.isNullOrEmpty()) {
                    error(401, "bad_credentials", "Wrong username or password.")
                } else {
                    token = "token-${nextPair.getAndIncrement()}"
                    devices += FakeDevice(currentDeviceId, body["deviceName"]?.jsonPrimitive?.content ?: "Android")
                    json(buildJsonObject { put("token", token) })
                }
            }
            "/v1/auth/start" -> MockResponse().setResponseCode(202).setHeader("Content-Type", "application/json").setBody("{}")
            "/v1/auth/verify" -> {
                if (body["code"]?.jsonPrimitive?.content != "12345678") {
                    error(401, "bad_code", "That code is wrong or expired.")
                } else {
                    token = "cloud-acct.${nextPair.getAndIncrement()}"
                    devices += FakeDevice(currentDeviceId, body["deviceName"]?.jsonPrimitive?.content ?: "Android")
                    json(buildJsonObject {
                        put("token", token)
                        put("isNew", false)
                    })
                }
            }
            else -> error(404, "not_found", "Not found")
        }
    }

    private fun handleChanges(query: String): MockResponse {
        if (forceResetOnce) {
            forceResetOnce = false
            return json(buildJsonObject {
                put("docs", buildJsonArray { })
                put("next", 0)
                put("more", false)
                put("reset", true)
            })
        }
        val since = queryParam(query, "since")?.toLongOrNull() ?: 0
        val limit = (queryParam(query, "limit")?.toIntOrNull() ?: 500).coerceIn(1, 500)
        val all = docs.values.filter { it.rev > since }.sortedBy { it.rev }
        val page = all.take(limit)
        val next = page.maxOfOrNull { it.rev } ?: since
        return json(buildJsonObject {
            put("docs", buildJsonArray { page.forEach { add(envelope(it)) } })
            put("next", next)
            put("more", all.size > page.size)
            put("reset", false)
        })
    }

    private fun handlePush(bodyBytes: ByteArray): MockResponse {
        val root = runCatching { Json.parseToJsonElement(String(bodyBytes, Charsets.UTF_8)).jsonObject }
            .getOrNull() ?: return error(400, "bad_request", "Bad JSON")
        val incoming = root["docs"]?.jsonArray ?: return error(400, "bad_request", "No docs")
        alwaysConflict?.let { template ->
            val rev = ++revCounter
            val conflict = template.copy(rev = rev)
            docs[conflict.id] = conflict
            return json(
                buildJsonObject {
                    put("code", "conflict")
                    put("conflicts", buildJsonArray { add(envelope(conflict)) })
                },
                status = 409,
            )
        }
        val conflicts = ArrayList<FakeDoc>()
        val parsed = ArrayList<FakeDoc>()
        for (element in incoming) {
            val obj = element.jsonObject
            val id = obj.requiredString("id")
            val kind = obj.requiredString("kind")
            val baseRev = obj["baseRev"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0
            val deleted = obj["deleted"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false
            val blobs = (obj["blobs"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
            val body = obj["body"]?.takeIf { it !is JsonNull }
            val current = docs[id]
            val currentRev = current?.rev ?: 0
            val baseOk = when {
                current == null -> baseRev == 0L
                current.deleted && baseRev == 0L -> true
                else -> baseRev == currentRev
            }
            if (!baseOk) {
                if (current != null) conflicts += current
                continue
            }
            if (!deleted) {
                val missing = blobs.filter { it !in blobs }
                if (missing.isNotEmpty()) {
                    return json(
                        buildJsonObject {
                            put("code", "missing_blob")
                            put("blobs", buildJsonArray { missing.forEach { add(JsonPrimitive(it)) } })
                        },
                        status = 422,
                    )
                }
            }
            parsed += FakeDoc(id, kind, 0, deleted, blobs, body)
        }
        if (conflicts.isNotEmpty()) {
            return json(
                buildJsonObject {
                    put("code", "conflict")
                    put("conflicts", buildJsonArray { conflicts.forEach { add(envelope(it)) } })
                },
                status = 409,
            )
        }
        val mutableRevs = LinkedHashMap<String, Long>()
        for (doc in parsed) {
            val rev = ++revCounter
            docs[doc.id] = doc.copy(rev = rev)
            mutableRevs[doc.id] = rev
        }
        return json(buildJsonObject {
            put("revs", buildJsonObject { mutableRevs.forEach { (id, rev) -> put(id, rev) } })
            put("next", revCounter)
        })
    }

    private fun handleBlob(method: String, id: String, bodyBytes: ByteArray): MockResponse = when (method) {
        "HEAD" -> MockResponse().setResponseCode(if (id in blobs) 200 else 404)
        "PUT" -> {
            blobs[id] = bodyBytes
            json(buildJsonObject { })
        }
        "GET" -> {
            val bytes = blobs[id] ?: return MockResponse().setResponseCode(404)
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/octet-stream")
                .setBody(Buffer().write(bytes))
        }
        else -> error(405, "method", "Not allowed")
    }

    private fun envelope(doc: FakeDoc): JsonObject = buildJsonObject {
        put("id", doc.id)
        put("kind", doc.kind)
        put("rev", doc.rev)
        put("deleted", doc.deleted)
        put("blobs", buildJsonArray { doc.blobs.forEach { add(JsonPrimitive(it)) } })
        put("body", if (doc.deleted) JsonNull else doc.body ?: JsonNull)
    }

    private fun json(obj: JsonObject, status: Int = 200): MockResponse =
        MockResponse()
            .setResponseCode(status)
            .setHeader("Content-Type", "application/json")
            .setBody(SyncJson.encodeToString(JsonElement.serializer(), obj))

    private fun error(status: Int, code: String, message: String): MockResponse =
        json(
            buildJsonObject {
                put("code", code)
                put("message", message)
            },
            status,
        )

    private fun queryParam(query: String, name: String): String? =
        query.split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')
}
