package com.reciperepository.app.sync

import androidx.room.withTransaction
import com.reciperepository.app.BuildConfig
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.LinkDocEntity
import com.reciperepository.app.data.db.LinkStateEntity
import com.reciperepository.app.data.db.SyncDocEntity
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.domain.sync.ChatDoc
import com.reciperepository.app.domain.sync.DocState
import com.reciperepository.app.domain.sync.NoteDoc
import com.reciperepository.app.domain.sync.NoteVersionRef
import com.reciperepository.app.domain.sync.RecipeDoc
import com.reciperepository.app.domain.sync.SyncJson
import com.reciperepository.app.domain.sync.SyncKind
import com.reciperepository.app.domain.sync.VersionDoc
import com.reciperepository.app.domain.sync.VersionRef
import com.reciperepository.app.domain.sync.checkedChat
import com.reciperepository.app.domain.sync.checkedNote
import com.reciperepository.app.domain.sync.checkedRecipe
import com.reciperepository.app.domain.sync.checkedVersion
import com.reciperepository.app.domain.sync.mergeChat
import com.reciperepository.app.domain.sync.mergeNote
import com.reciperepository.app.domain.sync.mergeRecipe
import com.reciperepository.app.domain.sync.mergeVersion
import com.reciperepository.app.domain.sync.planVersionClash
import java.util.Base64
import java.util.logging.Level
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.OkHttpClient

/** The three stops of the cloud Delete control. */
enum class DeleteScope { Cloud, Local, All }

sealed interface DeleteResult {
    data class Done(val message: String) : DeleteResult
    data class Failed(val message: String) : DeleteResult
}

sealed interface SyncRunResult {
    data object NotLinked : SyncRunResult
    data class Success(val rejected: Int = 0) : SyncRunResult
    data class Failed(val message: String) : SyncRunResult
    data class Unlinked(val message: String) : SyncRunResult
}

/** The guard text for stop 2 when this is the only linked device and no passphrase is set. */
const val ONLY_DEVICE_GUARD: String =
    "This is the only device that can unlock your cloud recipes. Set a sync passphrase first."

const val CLOUD_DELETED_MESSAGE: String = "Your cloud account was deleted. Recipes on this device are kept."
const val SYNC_SIGNED_OUT_MESSAGE: String = "Sync was signed out. Recipes on this device are kept."

/**
 * The sync loop for one linked hub: pull changes, merge 409 conflicts, push
 * local changes, all under one Mutex. Token and cloud library key live in
 * SecretStore; the hub never sees plaintext cloud bodies or blobs.
 */
class SyncEngine(
    private val db: AppDatabase,
    private val images: ImageStore,
    private val secrets: SecretStore,
    private val http: OkHttpClient,
    private val clock: () -> String = { stamp() },
) {
    private val syncDao = db.syncDao()
    private val settingsDao = db.settingsDao()
    private val store = DocumentStore(db, images)
    private val mutex = Mutex()
    private val log = Logger.getLogger("SyncEngine")

    fun observeLinkState(): Flow<LinkStateEntity?> = syncDao.observeLinkState()

    suspend fun linkState(): LinkStateEntity? = syncDao.linkState()

    suspend fun link(hub: HubKind, baseUrl: String, token: String, libraryKey: ByteArray?) = mutex.withLock {
        val normalised = baseUrl.trim().trimEnd('/')
        require(normalised.startsWith("http://") || normalised.startsWith("https://")) {
            "Sync server address must start with http:// or https://."
        }
        secrets.put(TOKEN_SECRET, token)
        if (libraryKey != null) {
            secrets.put(KEY_SECRET, Base64.getEncoder().encodeToString(libraryKey))
        } else {
            secrets.delete(KEY_SECRET)
        }
        db.withTransaction {
            syncDao.clearLinkDocs()
            syncDao.clearLinkState()
            syncDao.putLinkState(
                LinkStateEntity(
                    id = 1,
                    hub = hub.wire,
                    hubUrl = normalised,
                    lastRev = 0,
                    lastSyncedAt = null,
                    lastError = null,
                    conflictCount = 0,
                    devices = null,
                    hasPassphrase = null,
                    notice = null,
                ),
            )
        }
        settingsDao.remove(SYNC_NOTICE_KEY)
    }

    suspend fun unlinkKeepLocal(): String = mutex.withLock {
        val state = syncDao.linkState()
        if (state != null) {
            val hub = HubKind.parse(state.hub)
            val token = secrets.get(TOKEN_SECRET)
            if (hub != null && token != null) {
                val client = SyncClient(http, state.hubUrl, hub, token, readLibraryKey())
                try {
                    client.deleteThisDevice()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The token is forgotten locally even when the hub is unreachable.
                }
            }
        }
        forgetLink()
        settingsDao.remove(SYNC_NOTICE_KEY)
        "Unlinked. Recipes on this device are kept."
    }

    suspend fun syncNow(): SyncRunResult = mutex.withLock {
        val state = syncDao.linkState() ?: return@withLock SyncRunResult.NotLinked
        val hub = HubKind.parse(state.hub) ?: return@withLock SyncRunResult.NotLinked
        val token = secrets.get(TOKEN_SECRET)
        if (token == null) {
            forgetLink()
            return@withLock SyncRunResult.Unlinked(SYNC_SIGNED_OUT_MESSAGE)
        }
        val client = SyncClient(http, state.hubUrl, hub, token, readLibraryKey())
        val ctx = Context(state, hub, client, readLibraryKey())
        try {
            val rejected = withContext(Dispatchers.IO) { runLoop(ctx) }
            val latest = syncDao.linkState() ?: return@withLock SyncRunResult.NotLinked
            val next = latest.copy(
                lastSyncedAt = clock(),
                lastError = null,
                conflictCount = 0,
            )
            syncDao.putLinkState(next)
            SyncRunResult.Success(rejected)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SyncException.Network) {
            updateError("Offline")
            SyncRunResult.Failed("Offline")
        } catch (e: SyncException.Http) {
            when {
                e.status == 401 -> {
                    forgetLink()
                    settingsDao.set(SYNC_NOTICE_KEY, SYNC_SIGNED_OUT_MESSAGE, clock())
                    SyncRunResult.Unlinked(SYNC_SIGNED_OUT_MESSAGE)
                }
                e.status == 410 || e.code == "account_deleted" -> {
                    forgetLink()
                    settingsDao.set(SYNC_NOTICE_KEY, CLOUD_DELETED_MESSAGE, clock())
                    SyncRunResult.Unlinked(CLOUD_DELETED_MESSAGE)
                }
                else -> {
                    val message = e.message
                    updateError(message)
                    SyncRunResult.Failed(message)
                }
            }
        } catch (e: SyncBusyException) {
            val message = e.message ?: "Sync is busy, will retry"
            updateError(message, e.conflicts)
            SyncRunResult.Failed(message)
        } catch (e: SyncException.BadDocument) {
            log.log(Level.WARNING, "Skipped invalid sync document ${e.docId}")
            updateError("Couldn't read a change from another device.")
            SyncRunResult.Failed("Couldn't read a change from another device.")
        } catch (e: Exception) {
            log.log(Level.WARNING, "Sync failed: ${e.javaClass.simpleName}")
            updateError("Sync failed. Try again.")
            SyncRunResult.Failed("Sync failed. Try again.")
        }
    }

    /** Refreshes devices/passphrase/notice for the settings screen; null when offline. */
    suspend fun refreshAccount(): AccountInfo? = mutex.withLock {
        val state = syncDao.linkState() ?: return@withLock null
        val hub = HubKind.parse(state.hub) ?: return@withLock null
        val token = secrets.get(TOKEN_SECRET) ?: return@withLock null
        val client = SyncClient(http, state.hubUrl, hub, token, readLibraryKey())
        try {
            val info = client.account()
            val latest = syncDao.linkState() ?: state
            syncDao.putLinkState(
                latest.copy(
                    devices = info.devices,
                    hasPassphrase = info.hasPassphrase,
                    notice = info.notice,
                ),
            )
            info
        } catch (_: SyncException) {
            null
        }
    }

    suspend fun devices(): List<DeviceInfo>? {
        val state = syncDao.linkState() ?: return null
        val hub = HubKind.parse(state.hub) ?: return null
        val token = secrets.get(TOKEN_SECRET) ?: return null
        val client = SyncClient(http, state.hubUrl, hub, token, readLibraryKey())
        return try {
            client.devices()
        } catch (_: SyncException) {
            null
        }
    }

    suspend fun removeDevice(id: String): Boolean {
        val state = syncDao.linkState() ?: return false
        val hub = HubKind.parse(state.hub) ?: return false
        val token = secrets.get(TOKEN_SECRET) ?: return false
        val client = SyncClient(http, state.hubUrl, hub, token, readLibraryKey())
        return try {
            client.deleteDevice(id)
            true
        } catch (_: SyncException) {
            false
        }
    }

    suspend fun setPassphrase(passphrase: String) = mutex.withLock {
        require(passphrase.isNotEmpty()) { "Enter a sync passphrase." }
        val state = syncDao.linkState() ?: throw IllegalStateException("Sync is not linked.")
        val hub = HubKind.parse(state.hub) ?: throw IllegalStateException("Sync is not linked.")
        val token = secrets.get(TOKEN_SECRET) ?: throw IllegalStateException("Sync is not linked.")
        val key = readLibraryKey() ?: throw IllegalStateException("The cloud library key is missing.")
        val wrapped = SyncCrypto.wrapKey(key, passphrase)
        val client = SyncClient(http, state.hubUrl, hub, token, key)
        client.putKey(wrapped)
        val latest = syncDao.linkState() ?: state
        syncDao.putLinkState(latest.copy(hasPassphrase = true))
    }

    /** The key QR payload; only call after an explicit tap. */
    suspend fun keyQrPayload(): String? = readLibraryKey()?.let(SyncCrypto::encodeKeyQr)

    suspend fun takeNotice(): String? {
        val value = settingsDao.value(SYNC_NOTICE_KEY) ?: return null
        settingsDao.remove(SYNC_NOTICE_KEY)
        return value
    }

    suspend fun guardApplies(): Boolean {
        val state = syncDao.linkState() ?: return true
        val devices = state.devices
        val hasPassphrase = state.hasPassphrase
        if (devices == null || hasPassphrase == null) return true
        return devices <= 1 && !hasPassphrase
    }


    /** Debug builds only: seed a linked cloud state so the Delete control can be smoke-tested without a hub. */
    suspend fun debugSeedCloudLinkForSmoke() {
        if (!BuildConfig.DEBUG) return
        val key = SyncCrypto.newLibraryKey()
        secrets.put(TOKEN_SECRET, "debug-token")
        secrets.put(KEY_SECRET, Base64.getEncoder().encodeToString(key))
        db.withTransaction {
            syncDao.clearLinkDocs()
            syncDao.clearLinkState()
            syncDao.putLinkState(
                LinkStateEntity(
                    id = 1,
                    hub = HubKind.Cloud.wire,
                    hubUrl = "https://cloud.invalid",
                    lastRev = 0,
                    lastSyncedAt = clock(),
                    lastError = null,
                    conflictCount = 0,
                    devices = 2,
                    hasPassphrase = false,
                    notice = null,
                ),
            )
        }
    }

    /** The Delete control, in the order SYNC.md requires. */
    suspend fun delete(scope: DeleteScope): DeleteResult = mutex.withLock {
        val state = syncDao.linkState()
            ?: return@withLock DeleteResult.Failed("Sync is not linked.")
        if (state.hub != HubKind.Cloud.wire) {
            return@withLock DeleteResult.Failed("Delete is only for cloud links.")
        }
        val token = secrets.get(TOKEN_SECRET)
        val key = readLibraryKey()
        val client = if (token != null) SyncClient(http, state.hubUrl, HubKind.Cloud, token, key) else null
        // Stop 1/3: delete the cloud account before touching anything locally.
        if (scope != DeleteScope.Local) {
            if (client == null) {
                return@withLock DeleteResult.Failed("Couldn't reach the cloud. Nothing was deleted.")
            }
            try {
                client.deleteAccount()
            } catch (e: SyncException.Http) {
                if (e.status != 410 && e.code != "account_deleted") {
                    return@withLock DeleteResult.Failed("Couldn't reach the cloud. Nothing was deleted.")
                }
            } catch (_: SyncException) {
                return@withLock DeleteResult.Failed("Couldn't reach the cloud. Nothing was deleted.")
            } catch (_: Exception) {
                return@withLock DeleteResult.Failed("Couldn't reach the cloud. Nothing was deleted.")
            }
        } else {
            // Stop 2: re-check the guard with fresh account facts when reachable.
            var fresh: AccountInfo? = null
            if (client != null) {
                fresh = try {
                    client.account()
                } catch (_: SyncException) {
                    null
                }
            }
            val devices = fresh?.devices ?: state.devices
            val hasPassphrase = fresh?.hasPassphrase ?: state.hasPassphrase
            if (fresh != null) {
                syncDao.putLinkState(state.copy(devices = fresh.devices, hasPassphrase = fresh.hasPassphrase, notice = fresh.notice))
            }
            if (devices == null || hasPassphrase == null || (devices <= 1 && !hasPassphrase)) {
                return@withLock DeleteResult.Failed(ONLY_DEVICE_GUARD)
            }
            // Stop 2: revoke this device best effort; offline is fine.
            if (client != null) {
                try {
                    client.deleteThisDevice()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best effort: the token is forgotten locally anyway.
                }
            }
        }
        // Unlink before any local wipe so the wipe's tombstones have nowhere to go.
        forgetLink()
        settingsDao.remove(SYNC_NOTICE_KEY)
        if (scope != DeleteScope.Cloud) {
            store.wipeLibrary()
        }
        val message = when (scope) {
            DeleteScope.Cloud -> "Cloud account deleted. Recipes on this device are kept."
            DeleteScope.Local -> "Recipes deleted from this device. Your cloud account is untouched."
            DeleteScope.All -> "Cloud account and this device's recipes deleted."
        }
        DeleteResult.Done(message)
    }

    // ---- loop internals ----

    private data class Context(
        var state: LinkStateEntity,
        val hub: HubKind,
        val client: SyncClient,
        val libraryKey: ByteArray?,
    )

    private suspend fun runLoop(ctx: Context): Int {
        var rejected = 0
        var rounds = 0
        while (rounds < 6) {
            rejected += pullAll(ctx)
            pushAll(ctx)
            rejected += pullAll(ctx)
            if (syncDao.pendingPush().isEmpty()) return rejected
            rounds += 1
        }
        // Local edits arrived while pushing; one more push attempt next trigger handles them.
        return rejected
    }

    private suspend fun pullAll(ctx: Context): Int {
        var rejected = 0
        var resetDone = false
        while (true) {
            val page = ctx.client.changes(ctx.state.lastRev, 500)
            if (page.reset) {
                if (resetDone) throw SyncException.Http(409, null, "Sync is busy, will retry")
                resetDone = true
                db.withTransaction { syncDao.clearLinkDocs() }
                ctx.state = ctx.state.copy(lastRev = 0)
                syncDao.putLinkState(ctx.state)
                continue
            }
            rejected += applyChanges(ctx, page.docs, skipIds = emptySet())
            val nextRev = maxOf(ctx.state.lastRev, page.next)
            if (nextRev != ctx.state.lastRev) {
                ctx.state = ctx.state.copy(lastRev = nextRev)
                syncDao.putLinkState(ctx.state)
            }
            if (!page.more) break
            if (page.docs.isEmpty() && page.next <= nextRev) break
        }
        return rejected
    }

    private suspend fun pullSkipping(ctx: Context, skipIds: Set<String>): Int {
        var rejected = 0
        while (true) {
            val page = ctx.client.changes(ctx.state.lastRev, 500)
            if (page.reset) {
                db.withTransaction { syncDao.clearLinkDocs() }
                ctx.state = ctx.state.copy(lastRev = 0)
                syncDao.putLinkState(ctx.state)
                continue
            }
            rejected += applyChanges(ctx, page.docs, skipIds)
            val nextRev = maxOf(ctx.state.lastRev, page.next)
            if (nextRev != ctx.state.lastRev) {
                ctx.state = ctx.state.copy(lastRev = nextRev)
                syncDao.putLinkState(ctx.state)
            }
            if (!page.more) break
            if (page.docs.isEmpty() && page.next <= nextRev) break
        }
        return rejected
    }

    private suspend fun applyChanges(ctx: Context, docs: List<WireDoc>, skipIds: Set<String>): Int {
        var rejected = 0
        for (doc in docs) {
            if (doc.id in skipIds) continue
            try {
                processChange(ctx, doc)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SyncException.BadDocument) {
                rejected += 1
                log.log(Level.WARNING, "Skipped sync document ${e.docId}: ${e.message}")
            } catch (e: IllegalArgumentException) {
                rejected += 1
                log.log(Level.WARNING, "Skipped sync document ${doc.id}: ${e.message}")
            } catch (_: SerializationException) {
                rejected += 1
                log.log(Level.WARNING, "Skipped sync document ${doc.id}: invalid JSON")
            } catch (e: SyncException.Http) {
                throw e
            }
        }
        return rejected
    }

    private suspend fun processChange(ctx: Context, doc: WireDoc) {
        val localRow = syncDao.doc(doc.id)
        val link = syncDao.linkDoc(doc.id)
        val appliedSeq = link?.appliedSeq ?: 0L
        val dirty = localRow != null && localRow.seq > appliedSeq
        if (dirty) return
        if (link != null && link.hubRev == doc.rev) return

        if (doc.deleted) {
            val photos = photosFor(doc.kind, doc.id)
            db.withTransaction { applyTombstoneInTx(doc) }
            if (photos.isNotEmpty()) images.delete(photos)
            return
        }

        val validated = try {
            store.validate(doc.kind, doc)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            throw SyncException.BadDocument(doc.id, e.message ?: "invalid body")
        }
        val oldPhoto = existingPhoto(validated, doc.id)
        val photoPath = resolvePhoto(ctx, validated, oldPhoto, doc.id)
        try {
            db.withTransaction {
                checkParent(validated)
                applyBodyInTx(doc, validated, photoPath)
            }
        } catch (e: Exception) {
            if (photoPath != null && photoPath != oldPhoto) images.delete(listOf(photoPath))
            throw e
        }
        if (oldPhoto != null && oldPhoto != photoPath) {
            images.delete(listOf(oldPhoto))
        }
    }

    private suspend fun existingPhoto(body: ValidatedBody, docId: String): String? = when (body) {
        is ValidatedBody.Recipe -> store.existingRecipePhoto(docId)
        is ValidatedBody.Note -> store.existingNotePhoto(docId)
        else -> null
    }

    private suspend fun photosFor(kind: SyncKind, id: String): List<String> = when (kind) {
        SyncKind.Recipe -> store.recipePhotoPaths(id)
        SyncKind.Note -> listOfNotNull(store.notePhotoPath(id))
        else -> emptyList()
    }

    private suspend fun resolvePhoto(
        ctx: Context,
        body: ValidatedBody,
        oldPhoto: String?,
        docId: String,
    ): String? {
        val blob = when (body) {
            is ValidatedBody.Recipe -> body.doc.photo
            is ValidatedBody.Note -> body.doc.photo
            else -> null
        } ?: return null
        return store.localPhotoPath(ctx.client, ctx.hub, ctx.libraryKey, oldPhoto, blob)
            ?: throw SyncException.BadDocument(docId, "blob $blob is missing")
    }

    private suspend fun checkParent(body: ValidatedBody) {
        val recipeId = when (body) {
            is ValidatedBody.Recipe -> return
            is ValidatedBody.Version -> body.doc.recipeId
            is ValidatedBody.Note -> body.doc.recipeId
            is ValidatedBody.Chat -> body.doc.recipeId
        }
        require(store.recipeExists(recipeId)) { "recipe $recipeId is missing" }
    }

    /** Applies a present document and records link_docs; returns changed doc ids. */
    private suspend fun applyBodyInTx(
        doc: WireDoc,
        body: ValidatedBody,
        photoPath: String?,
        keepDirty: Set<String> = emptySet(),
    ): List<String> {
        val before = syncDao.counter()
        val dirty = keepDirty.toMutableSet()
        if (body is ValidatedBody.Version) {
            dirty += renumberVersionClash(body.doc, doc.id)
        }
        store.apply(doc.id, body, photoPath)
        val changed = syncDao.docsSince(before)
        for (cid in changed) {
            if (cid in dirty) continue
            val seq = syncDao.docSeq(cid) ?: 0
            val existing = syncDao.linkDoc(cid)
            val hubRev = if (cid == doc.id) doc.rev else existing?.hubRev ?: 0
            syncDao.putLinkDoc(LinkDocEntity(cid, hubRev, seq))
        }
        if (doc.id !in changed && doc.id !in dirty) {
            val seq = syncDao.docSeq(doc.id) ?: 0
            val existing = syncDao.linkDoc(doc.id)
            syncDao.putLinkDoc(LinkDocEntity(doc.id, doc.rev, maxOf(seq, existing?.appliedSeq ?: 0)))
        }
        return changed
    }

    private suspend fun renumberVersionClash(incoming: VersionDoc, incomingId: String): Set<String> {
        val clash = store.versionByNumber(incoming.recipeId, incoming.number)
        if (clash == null) return emptySet()
        val allVersions = store.versionsForRecipe(incoming.recipeId)
        val maxNumber = maxOf(
            store.maxVersionFor(incoming.recipeId),
            incoming.number,
            allVersions.maxOfOrNull { it.version } ?: 0,
        )
        if (clash.id == incomingId) return emptySet()
        val local = allVersions
            .filter { it.version == incoming.number }
            .map { VersionRef(it.id, it.version, it.createdAt, JsonObject(emptyMap())) }
        if (local.isEmpty()) return emptySet()
        val notes = store.localNotesForRecipe(incoming.recipeId)
            .map { NoteVersionRef(it.id, it.version) }
        val plan = planVersionClash(local, setOf(incoming.number), maxNumber, notes)
        val dirty = HashSet<String>()
        for (renumber in plan.renumbered) {
            store.renumberLocalVersion(renumber.id, renumber.newNumber)
            dirty += renumber.id
        }
        for (update in plan.noteUpdates) {
            store.moveNoteVersion(update.id, update.version, clock())
            dirty += update.id
        }
        return dirty
    }

    private suspend fun applyTombstoneInTx(doc: WireDoc) {
        val before = syncDao.counter()
        store.delete(doc.kind, doc.id)
        val changed = syncDao.docsSince(before)
        for (cid in changed) {
            val seq = syncDao.docSeq(cid) ?: 0
            val existing = syncDao.linkDoc(cid)
            val hubRev = if (cid == doc.id) doc.rev else existing?.hubRev ?: 0
            syncDao.putLinkDoc(LinkDocEntity(cid, hubRev, seq))
        }
        if (doc.id !in changed) {
            val seq = syncDao.docSeq(doc.id) ?: 0
            val existing = syncDao.linkDoc(doc.id)
            syncDao.putLinkDoc(LinkDocEntity(doc.id, doc.rev, maxOf(seq, existing?.appliedSeq ?: 0)))
        }
    }

    private suspend fun pushAll(ctx: Context) {
        var conflictRounds = 0
        while (true) {
            val pending = syncDao.pendingPush()
            if (pending.isEmpty()) return
            val batch = ArrayList<Pair<SyncDocEntity, BuiltDoc>>()
            var bytes = 0L
            for (item in pending) {
                val row = syncDao.doc(item.docId) ?: continue
                val built = store.build(row, ctx.hub, ctx.libraryKey) ?: continue
                val estimate = (built.body?.toString()?.toByteArray(Charsets.UTF_8)?.size ?: 0).toLong() * 2 + 2048
                if (batch.isNotEmpty() && (batch.size >= 100 || bytes + estimate > 4L * 1024 * 1024)) break
                batch += row to built
                bytes += estimate
                if (batch.size >= 100) break
            }
            if (batch.isEmpty()) return
            val wireDocs = batch.map { (row, built) ->
                WireDoc(
                    id = built.docId,
                    kind = built.kind,
                    baseRev = row.seq.let { _ -> syncDao.linkDoc(built.docId)?.hubRev ?: 0L },
                    deleted = built.deleted,
                    blobs = built.blobs,
                    body = built.body,
                )
            }
            uploadBlobs(ctx, batch)
            try {
                val result = ctx.client.push(wireDocs)
                db.withTransaction {
                    for ((_, built) in batch) {
                        val rev = result.revs[built.docId] ?: continue
                        syncDao.putLinkDoc(LinkDocEntity(built.docId, rev, built.seq))
                    }
                }
            } catch (e: SyncException.Conflict) {
                conflictRounds += 1
                if (conflictRounds > MAX_CONFLICT_ROUNDS) {
                    throw SyncBusyException(e.conflicts.size)
                }
                // Fetch any remote versions/notes that arrived with the conflicting recipe.
                pullSkipping(ctx, e.conflicts.map { it.id }.toSet())
                mergeConflicts(ctx, e.conflicts)
            }
        }
    }

    private suspend fun uploadBlobs(ctx: Context, batch: List<Pair<SyncDocEntity, BuiltDoc>>) {
        for ((_, built) in batch) {
            for (id in built.blobs) {
                val data = built.blobBytes[id] ?: continue
                if (!ctx.client.headBlob(id)) {
                    ctx.client.putBlob(id, data)
                }
            }
        }
    }

    private suspend fun mergeConflicts(ctx: Context, conflicts: List<WireDoc>) {
        for (conflict in conflicts) {
            mergeOne(ctx, conflict)
        }
    }

    private suspend fun mergeOne(ctx: Context, remote: WireDoc) {
        val localRow = syncDao.doc(remote.id)
        val localLink = syncDao.linkDoc(remote.id)
        val localChanged = localRow != null && localRow.seq > (localLink?.appliedSeq ?: 0L)
        val localState = localRow?.let { rowState(ctx, it) }
        val remoteState = if (remote.deleted) DocState.Tombstone else DocState(false, remote.body)

        when (remote.kind) {
            SyncKind.Recipe -> {
                val maxVersion = store.maxVersionFor(remote.id)
                val result = mergeRecipe(
                    local = localState,
                    remote = remoteState,
                    localChanged = localChanged,
                    recipeId = remote.id,
                    nextVersion = maxVersion + 1,
                    now = clock(),
                )
                if (result.pushLocal) {
                    db.withTransaction {
                        if (result.extraVersion != null) {
                            insertExtraVersion(remote.id, result.extraVersion)
                        }
                        val existing = syncDao.linkDoc(remote.id)
                        syncDao.putLinkDoc(LinkDocEntity(remote.id, remote.rev, existing?.appliedSeq ?: 0))
                    }
                } else {
                    applyRemoteResult(ctx, remote, result.winner, result.extraVersion)
                }
            }
            SyncKind.Note -> {
                val result = mergeNote(localState, remoteState, localChanged)
                if (result.pushLocal) {
                    updateLocalWinnerLink(remote)
                } else {
                    applyRemoteResult(ctx, remote, result.winner, null)
                }
            }
            SyncKind.Chat -> {
                val result = mergeChat(localState, remoteState, localChanged)
                if (result.pushLocal) {
                    if (result.winner.deleted) {
                        updateLocalWinnerLink(remote)
                    } else {
                        val mergedDoc = remote.copy(deleted = false, body = result.winner.body)
                        val validated = try {
                            store.validate(SyncKind.Chat, mergedDoc)
                        } catch (e: Exception) {
                            throw SyncException.BadDocument(remote.id, e.message ?: "invalid merged chat")
                        }
                        db.withTransaction {
                            checkParent(validated)
                            applyBodyInTx(mergedDoc, validated, null, keepDirty = setOf(remote.id))
                            val existing = syncDao.linkDoc(remote.id)
                            syncDao.putLinkDoc(LinkDocEntity(remote.id, remote.rev, existing?.appliedSeq ?: 0))
                        }
                    }
                } else {
                    applyRemoteResult(ctx, remote, result.winner, null)
                }
            }
            SyncKind.Version -> {
                val result = mergeVersion(localState, remoteState, localChanged)
                if (result.pushLocal) {
                    updateLocalWinnerLink(remote)
                } else {
                    applyRemoteResult(ctx, remote, result.winner, null)
                }
            }
        }
    }

    private suspend fun rowState(ctx: Context, row: SyncDocEntity): DocState? {
        if (row.deleted) return DocState.Tombstone
        val built = store.build(row, ctx.hub, ctx.libraryKey) ?: return null
        if (built.deleted) return DocState.Tombstone
        return DocState(false, built.body)
    }

    private suspend fun updateLocalWinnerLink(remote: WireDoc) {
        db.withTransaction {
            val existing = syncDao.linkDoc(remote.id)
            syncDao.putLinkDoc(LinkDocEntity(remote.id, remote.rev, existing?.appliedSeq ?: 0))
        }
    }

    private suspend fun applyRemoteResult(
        ctx: Context,
        remote: WireDoc,
        winner: DocState,
        extraVersion: JsonObject?,
    ) {
        if (winner.deleted) {
            val photos = photosFor(remote.kind, remote.id)
            db.withTransaction { applyTombstoneInTx(remote.copy(deleted = true, body = null)) }
            if (photos.isNotEmpty()) images.delete(photos)
            return
        }
        val body = winner.body ?: throw SyncException.BadDocument(remote.id, "merged body is missing")
        val merged = remote.copy(deleted = false, body = body)
        val validated = try {
            store.validate(remote.kind, merged)
        } catch (e: Exception) {
            throw SyncException.BadDocument(remote.id, e.message ?: "invalid merged body")
        }
        val oldPhoto = existingPhoto(validated, remote.id)
        val photoPath = resolvePhoto(ctx, validated, oldPhoto, remote.id)
        try {
            db.withTransaction {
                checkParent(validated)
                applyBodyInTx(merged, validated, photoPath)
                if (extraVersion != null) insertExtraVersion(remote.id, extraVersion)
            }
        } catch (e: Exception) {
            if (photoPath != null && photoPath != oldPhoto) images.delete(listOf(photoPath))
            throw e
        }
        if (oldPhoto != null && oldPhoto != photoPath) images.delete(listOf(oldPhoto))
    }

    private suspend fun insertExtraVersion(recipeId: String, body: JsonObject) {
        val version = SyncJson.decodeFromJsonElement(VersionDoc.serializer(), body)
        val id = newId()
        store.insertVersionRow(
            id = id,
            recipeId = recipeId,
            number = version.number,
            label = version.label,
            snapshot = version.snapshot,
            createdAt = version.createdAt,
        )
        // A brand-new version is always dirty; it will push with its recipe batch.
        syncDao.putLinkDoc(LinkDocEntity(id, 0, 0))
    }

    // ---- state helpers ----

    private suspend fun updateError(message: String, conflicts: Int = 0) {
        val state = syncDao.linkState() ?: return
        syncDao.putLinkState(state.copy(lastError = message, conflictCount = conflicts))
    }

    private suspend fun forgetLink() {
        db.withTransaction {
            syncDao.clearLinkState()
            syncDao.clearLinkDocs()
        }
        secrets.delete(TOKEN_SECRET)
        secrets.delete(KEY_SECRET)
        secrets.delete(EMAIL_SECRET)
    }

    private suspend fun readLibraryKey(): ByteArray? {
        val stored = secrets.get(KEY_SECRET) ?: return null
        return runCatching { Base64.getDecoder().decode(stored) }.getOrNull()?.takeIf { it.size == SyncCrypto.LIBRARY_KEY_BYTES }
    }

    private class SyncBusyException(val conflicts: Int) : SyncException("Sync is busy, will retry")

    companion object {
        private const val MAX_CONFLICT_ROUNDS = 3
        const val TOKEN_SECRET = "sync:token"
        const val KEY_SECRET = "sync:library-key"
        const val EMAIL_SECRET = "sync:email"
        const val SYNC_NOTICE_KEY = "sync_notice"
    }
}
