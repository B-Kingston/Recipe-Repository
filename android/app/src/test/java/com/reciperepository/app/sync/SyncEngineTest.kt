package com.reciperepository.app.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.ChangeState
import com.reciperepository.app.data.db.ChatRole
import com.reciperepository.app.data.repo.AnswerProposal
import com.reciperepository.app.data.repo.ChatRepository
import com.reciperepository.app.data.repo.RecipeDetails
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.NoteRepository
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.fakeJpeg
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.RecipeSnapshot
import com.reciperepository.app.domain.Section
import com.reciperepository.app.domain.sync.SyncKind
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncEngineTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var images: com.reciperepository.app.data.repo.ImageStore
    private lateinit var secrets: SecretStore
    private lateinit var recipes: RecipeRepository
    private lateinit var notes: NoteRepository
    private lateinit var chats: ChatRepository
    private lateinit var engine: SyncEngine
    private lateinit var hub: FakeSyncHub
    private val extraHubs = ArrayList<FakeSyncHub>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = testDatabase(context)
        images = testImages(context)
        secrets = TestSecrets.create(context)
        recipes = RecipeRepository(db, images)
        notes = NoteRepository(db, images)
        chats = ChatRepository(db, recipes)
        engine = SyncEngine(db, images, secrets, OkHttpClient())
        hub = FakeSyncHub(cloud = false)
    }

    @After
    fun tearDown() {
        hub.shutdown()
        extraHubs.forEach {
            try {
                it.shutdown()
            } catch (_: Exception) {
            }
        }
        db.close()
        com.reciperepository.app.data.clearImages(context)
    }

    private fun cloudHub(key: ByteArray): FakeSyncHub =
        FakeSyncHub(cloud = true, cloudKey = key).also { extraHubs += it }

    private suspend fun localRecipeBody(id: String, cloudKey: ByteArray? = null): JsonObject {
        val row = db.syncDao().doc(id) ?: error("no sync doc $id")
        val built = DocumentStore(db, images).build(row, if (cloudKey == null) HubKind.Server else HubKind.Cloud, cloudKey)
            ?: error("recipe did not build")
        return built.body ?: error("recipe has no body")
    }

    @Test
    fun pushesPullsAndSuppressesEcho() = runBlocking {
        val recipeId = recipes.createRecipe(generatedRecipe(title = "Shakshuka"))
        recipes.uploadThumbnail(recipeId, fakeJpeg(1))
        engine.link(HubKind.Server, hub.baseUrl, hub.token, null)

        assertTrue(engine.syncNow() is SyncRunResult.Success)
        val pushed = hub.plainBody(recipeId) ?: error("recipe was not pushed")
        assertEquals("Shakshuka", pushed["title"]?.jsonPrimitive?.content)
        val photoBytes = images.read(db.recipeDao().find(recipeId)?.thumbnailPath ?: error("no photo")) ?: error("photo missing")
        val blobId = SyncCrypto.sha256Hex(photoBytes)
        assertTrue(hub.blobs.containsKey(blobId))
        assertTrue(db.syncDao().pendingPush().isEmpty())

        hub.resetRequests()
        assertTrue(engine.syncNow() is SyncRunResult.Success)
        assertTrue(
            "a pulled or already-pushed doc must not echo back",
            hub.requests.none { it.method == "POST" && it.path.startsWith("/v1/push") },
        )

        val remoteBody = JsonObject(
            pushed + mapOf(
                "title" to JsonPrimitive("Remote shakshuka"),
                "plateName" to JsonPrimitive("Remote"),
                "updatedAt" to JsonPrimitive("2030-01-01T00:00:00.000000Z"),
            ),
        )
        hub.updateRemoteDoc(recipeId, remoteBody)
        assertTrue(engine.syncNow() is SyncRunResult.Success)
        val local = db.recipeDao().find(recipeId) ?: error("recipe disappeared")
        assertEquals("Remote shakshuka", local.title)
        assertEquals("2030-01-01T00:00:00.000000Z", local.updatedAt)
        assertTrue(db.syncDao().pendingPush().isEmpty())

        val photoPath = local.thumbnailPath
        assertNotNull(photoPath)
        hub.putRemoteDoc(recipeId, SyncKind.Recipe, null, deleted = true)
        assertTrue(engine.syncNow() is SyncRunResult.Success)
        assertNull(db.recipeDao().find(recipeId))
        assertNull(images.read(photoPath ?: ""))
    }

    @Test
    fun dirtyLocalConflictMergesAndKeepsLosingRecipeAsVersion() = runBlocking {
        val recipeId = recipes.createRecipe(generatedRecipe(title = "Shakshuka"))
        engine.link(HubKind.Server, hub.baseUrl, hub.token, null)
        assertTrue(engine.syncNow() is SyncRunResult.Success)

        val pushed = hub.plainBody(recipeId) ?: error("not pushed")
        val remoteOld = JsonObject(
            pushed + mapOf(
                "title" to JsonPrimitive("Remote old"),
                "plateName" to JsonPrimitive("Remote old"),
                "description" to JsonPrimitive("Remote description."),
                "updatedAt" to JsonPrimitive("2000-01-01T00:00:00.000000Z"),
            ),
        )
        hub.updateRemoteDoc(recipeId, remoteOld)
        assertTrue(recipes.updateRecipe(recipeId, RecipeDetails(title = "Local new")))
        assertTrue(engine.syncNow() is SyncRunResult.Success)
        val local = db.recipeDao().find(recipeId) ?: error("recipe disappeared")
        assertEquals("Local new", local.title)
        val hubBody = hub.plainBody(recipeId) ?: error("not on hub")
        assertEquals("Local new", hubBody["title"]?.jsonPrimitive?.content)
        val extraVersions = db.versionDao().forExport(recipeId).filter { it.label == "From another device" }
        assertEquals(1, extraVersions.size)
        val snapshot = AppJson.decodeFromString(RecipeSnapshot.serializer(), extraVersions.single().snapshot)
        assertEquals("Remote old", snapshot.title)
        assertTrue(db.syncDao().pendingPush().isEmpty())
    }

    @Test
    fun remoteVersionNumberClashRenumbersLocalVersionAndNotes() = runBlocking {
        val recipeId = recipes.createRecipe(generatedRecipe())
        val snapshot = RecipeSnapshot(
            title = "Local four",
            plateName = "Local four",
            description = "",
            servings = 4,
            prepMinutes = 10,
            cookMinutes = 20,
            ingredients = emptyList(),
            steps = emptyList(),
        )
        val localVersionId = "11111111-1111-4111-8111-111111111111"
        val store = DocumentStore(db, images)
        store.insertVersionRow(
            id = localVersionId,
            recipeId = recipeId,
            number = 4,
            label = "Local four",
            snapshot = AppJson.encodeToJsonElement(RecipeSnapshot.serializer(), snapshot),
            createdAt = "2026-12-10T09:00:00.000000Z",
        )
        notes.insertNote(recipeId, 4, "Saved while on v4.")
        val note = db.noteDao().forRecipe(recipeId).single()
        assertEquals(4L, note.version)

        val hubSnap = snapshot.copy(title = "Hub four", plateName = "Hub four")
        val hubVersionId = "22222222-2222-4222-8222-222222222222"
        val hubVersionBody = buildJsonObject {
            put("recipeId", recipeId)
            put("number", 4)
            put("label", "Hub four")
            put("snapshot", AppJson.encodeToJsonElement(RecipeSnapshot.serializer(), hubSnap))
            put("createdAt", "2026-12-09T09:00:00.000000Z")
        }
        hub.putRemoteDoc(hubVersionId, SyncKind.Version, hubVersionBody)
        engine.link(HubKind.Server, hub.baseUrl, hub.token, null)
        assertTrue(engine.syncNow() is SyncRunResult.Success)

        val localVersion = db.versionDao().find(recipeId, 5)
        assertNotNull("the local v4 was renumbered to v5", localVersion)
        assertEquals("Local four", localVersion?.label)
        assertEquals("Hub four", db.versionDao().find(recipeId, 4)?.label)
        assertEquals(5L, db.noteDao().forRecipe(recipeId).single().version)
        val renumbered = hub.docs[localVersionId] ?: error("renumbered local version was not pushed")
        val renumberedBody = hubBody(renumbered)
        assertEquals(5L, renumberedBody["number"]?.jsonPrimitive?.content?.toLong())
        assertTrue(db.syncDao().pendingPush().isEmpty())
    }

    private fun hubBody(doc: FakeSyncHub.FakeDoc): JsonObject {
        val body = doc.body ?: error("doc ${doc.id} has no body")
        return if (body is JsonPrimitive && hub.cloud) {
            val key = hub.cloudKey ?: error("no key")
            val text = String(SyncCrypto.openDocumentBody(key, doc.id, doc.kind, body.content), Charsets.UTF_8)
            kotlinx.serialization.json.Json.parseToJsonElement(text) as JsonObject
        } else {
            body as JsonObject
        }
    }


    @Test
    fun notesAndChatSyncBothWaysIncludingNotePhotos() = runBlocking {
        val recipeId = recipes.createRecipe(generatedRecipe(title = "Notes"))
        notes.insertNote(recipeId, null, "Local note.", photo = fakeJpeg(5))
        val answerId = chats.startTurn(recipeId, "Can I swap?") ?: error("no answer")
        chats.finishAnswer(recipeId, answerId, "Yes.", "", AnswerProposal.None)
        engine.link(HubKind.Server, hub.baseUrl, hub.token, null)
        assertTrue(engine.syncNow() is SyncRunResult.Success)

        val note = db.noteDao().forRecipe(recipeId).single()
        val noteBody = hub.plainBody(note.id) ?: error("note not pushed")
        val oldPhotoPath = note.photoPath ?: error("note has no photo")
        val oldPhoto = images.read(oldPhotoPath) ?: error("photo missing")
        assertEquals(SyncCrypto.sha256Hex(oldPhoto), noteBody["photo"]?.jsonPrimitive?.content)
        assertTrue(hub.blobs.containsKey(SyncCrypto.sha256Hex(oldPhoto)))

        val newPhoto = fakeJpeg(6)
        val newBlobId = SyncCrypto.sha256Hex(newPhoto)
        hub.putRemoteBlob(newBlobId, newPhoto)
        val remoteNote = JsonObject(
            noteBody + mapOf(
                "body" to JsonPrimitive("Remote note."),
                "photo" to JsonPrimitive(newBlobId),
                "updatedAt" to JsonPrimitive("2030-03-03T00:00:00.000000Z"),
            ),
        )
        hub.updateRemoteDoc(note.id, remoteNote)
        val chatId = db.chatDao().thread(recipeId).first { it.role == ChatRole.Assistant }.id
        val chatBody = hub.plainBody(chatId) ?: error("chat not pushed")
        hub.updateRemoteDoc(chatId, JsonObject(chatBody + ("changeState" to JsonPrimitive("applied"))))
        assertTrue(engine.syncNow() is SyncRunResult.Success)

        val localNote = db.noteDao().forRecipe(recipeId).single()
        assertEquals("Remote note.", localNote.body)
        assertArrayEquals(newPhoto, images.read(localNote.photoPath ?: error("no new photo")))
        assertNull(images.read(oldPhotoPath))
        val localChat = db.chatDao().thread(recipeId).first { it.id == chatId }
        assertEquals(ChangeState.Applied, localChat.changeState)
        assertTrue(db.syncDao().pendingPush().isEmpty())
    }

    @Test
    fun cloudEncryptsBodiesAndBlobsEndToEnd() = runBlocking {
        val key = SyncCrypto.newLibraryKey()
        val cloud = cloudHub(key)
        val recipeId = recipes.createRecipe(generatedRecipe(title = "Secret soup"))
        recipes.uploadThumbnail(recipeId, fakeJpeg(2))
        engine.link(HubKind.Cloud, cloud.baseUrl, cloud.token, key)
        assertTrue(engine.syncNow() is SyncRunResult.Success)

        val stored = cloud.docs[recipeId] ?: error("not pushed")
        assertTrue("cloud body is an encrypted string", stored.body is JsonPrimitive)
        val encrypted = (stored.body as JsonPrimitive).content
        assertFalse(encrypted.contains("Secret soup"))
        val decrypted = String(SyncCrypto.openDocumentBody(key, recipeId, "recipe", encrypted), Charsets.UTF_8)
        assertTrue(decrypted.contains("Secret soup"))
        val photoPath = db.recipeDao().find(recipeId)?.thumbnailPath ?: error("no photo")
        val jpeg = images.read(photoPath) ?: error("photo missing")
        val blobId = SyncCrypto.blobId(HubKind.Cloud, key, jpeg)
        assertTrue(cloud.blobs.containsKey(blobId))
        assertFalse(cloud.blobs.getValue(blobId).contentEquals(jpeg))
        assertArrayEquals(jpeg, SyncCrypto.openBlob(key, blobId, cloud.blobs.getValue(blobId)))

        val plain = kotlinx.serialization.json.Json.parseToJsonElement(decrypted) as JsonObject
        val remoteBody = JsonObject(
            plain + mapOf(
                "title" to JsonPrimitive("Remote secret"),
                "updatedAt" to JsonPrimitive("2030-02-02T00:00:00.000000Z"),
            ),
        )
        cloud.updateRemoteDoc(recipeId, remoteBody)
        assertTrue(engine.syncNow() is SyncRunResult.Success)
        assertEquals("Remote secret", db.recipeDao().find(recipeId)?.title)
    }

    @Test
    fun unauthorizedAndDeletedCloudUnlinkButKeepLocalData() = runBlocking {
        val recipeId = recipes.createRecipe(generatedRecipe())
        engine.link(HubKind.Server, hub.baseUrl, hub.token, null)
        hub.forceUnauthorized = true
        val unauthorized = engine.syncNow()
        assertTrue(unauthorized is SyncRunResult.Unlinked)
        assertEquals(SYNC_SIGNED_OUT_MESSAGE, (unauthorized as SyncRunResult.Unlinked).message)
        assertNull(engine.linkState())
        assertNotNull(db.recipeDao().find(recipeId))
        assertNull(secrets.get(SyncEngine.TOKEN_SECRET))
        assertEquals(SYNC_SIGNED_OUT_MESSAGE, engine.takeNotice())

        val key = SyncCrypto.newLibraryKey()
        val cloud = cloudHub(key)
        engine.link(HubKind.Cloud, cloud.baseUrl, cloud.token, key)
        cloud.accountDeleted = true
        val gone = engine.syncNow()
        assertTrue(gone is SyncRunResult.Unlinked)
        assertEquals(CLOUD_DELETED_MESSAGE, (gone as SyncRunResult.Unlinked).message)
        assertNull(engine.linkState())
        assertNotNull(db.recipeDao().find(recipeId))
        assertNull(secrets.get(SyncEngine.KEY_SECRET))
        assertEquals(CLOUD_DELETED_MESSAGE, engine.takeNotice())
    }

    @Test
    fun resetClearsLinkDocsAndPushesDocumentsMissingFromTheHub() = runBlocking {
        val first = recipes.createRecipe(generatedRecipe(title = "First"))
        engine.link(HubKind.Server, hub.baseUrl, hub.token, null)
        assertTrue(engine.syncNow() is SyncRunResult.Success)
        val added = recipes.createRecipe(generatedRecipe(title = "Added after sync"))
        hub.forceResetOnce = true
        assertTrue(engine.syncNow() is SyncRunResult.Success)
        assertNotNull(hub.plainBody(first))
        assertNotNull("a local doc missing from the full pull is pushed", hub.plainBody(added))
    }

    @Test
    fun repeatedConflictsGiveUpWithBusyStatus() = runBlocking {
        val recipeId = recipes.createRecipe(generatedRecipe(title = "Shakshuka"))
        engine.link(HubKind.Server, hub.baseUrl, hub.token, null)
        assertTrue(engine.syncNow() is SyncRunResult.Success)
        val original = hub.docs[recipeId] ?: error("not on hub")
        val conflictTemplate = original.copy(id = recipeId, rev = 0, deleted = false)
        hub.alwaysConflict = conflictTemplate
        assertTrue(recipes.updateRecipe(recipeId, RecipeDetails(title = "Local busy")))
        val result = engine.syncNow()
        assertTrue(result is SyncRunResult.Failed)
        assertEquals("Sync is busy, will retry", (result as SyncRunResult.Failed).message)
        val state = engine.linkState() ?: error("unlinked on busy")
        assertEquals("Sync is busy, will retry", state.lastError)
        assertTrue(state.conflictCount > 0)
        assertEquals("Local busy", db.recipeDao().find(recipeId)?.title)
    }

    @Test
    fun offlineKeepsTheLibraryAndShowsOffline() = runBlocking {
        val recipeId = recipes.createRecipe(generatedRecipe())
        engine.link(HubKind.Server, hub.baseUrl, hub.token, null)
        hub.shutdown()
        val result = engine.syncNow()
        assertTrue(result is SyncRunResult.Failed)
        assertEquals("Offline", (result as SyncRunResult.Failed).message)
        assertEquals("Offline", engine.linkState()?.lastError)
        assertNotNull(db.recipeDao().find(recipeId))
    }

    @Test
    fun deleteControlStopsKeepTheirPlacesAndGuards() = runBlocking {
        val key = SyncCrypto.newLibraryKey()
        val cloud = cloudHub(key)
        val recipeId = recipes.createRecipe(generatedRecipe())
        recipes.uploadThumbnail(recipeId, fakeJpeg(3))
        val photoPath = db.recipeDao().find(recipeId)?.thumbnailPath ?: error("no photo")
        engine.link(HubKind.Cloud, cloud.baseUrl, cloud.token, key)
        assertTrue(engine.syncNow() is SyncRunResult.Success)

        // Stop 2 guard: only this device and no passphrase set.
        cloud.devices.clear()
        cloud.devices += FakeSyncHub.FakeDevice(JVM_CURRENT_DEVICE, "Only device")
        cloud.currentDeviceId = JVM_CURRENT_DEVICE
        cloud.wrappedKey = null
        val guarded = engine.delete(DeleteScope.Local)
        assertTrue(guarded is DeleteResult.Failed)
        assertEquals(ONLY_DEVICE_GUARD, (guarded as DeleteResult.Failed).message)
        assertNotNull(engine.linkState())
        assertNotNull(db.recipeDao().find(recipeId))
        assertEquals(0, cloud.accountDeleteCalls.get())
        assertEquals(0, cloud.deviceDeleteCalls.get())

        // Stop 2 allowed with another linked device; account untouched, local library and photos gone.
        cloud.devices += FakeSyncHub.FakeDevice("second-device", "Tablet")
        val local = engine.delete(DeleteScope.Local)
        assertTrue(local is DeleteResult.Done)
        assertEquals("Recipes deleted from this device. Your cloud account is untouched.", (local as DeleteResult.Done).message)
        assertNull(engine.linkState())
        assertNull(db.recipeDao().find(recipeId))
        assertTrue(db.syncDao().allDocs().isEmpty())
        assertNull(images.read(photoPath))
        assertEquals(0, cloud.accountDeleteCalls.get())
        assertEquals(1, cloud.deviceDeleteCalls.get())
        assertTrue(cloud.docs.isNotEmpty())

        // Stop 1: cloud account deleted, device library kept, link cleared.
        val recipe2 = recipes.createRecipe(generatedRecipe(title = "Kept"))
        engine.link(HubKind.Cloud, cloud.baseUrl, cloud.token, key)
        val deleteCloud = engine.delete(DeleteScope.Cloud)
        assertTrue(deleteCloud is DeleteResult.Done)
        assertEquals("Cloud account deleted. Recipes on this device are kept.", (deleteCloud as DeleteResult.Done).message)
        assertNull(engine.linkState())
        assertNotNull(db.recipeDao().find(recipe2))
        assertEquals(1, cloud.accountDeleteCalls.get())
    }

    @Test
    fun deleteStopsThreeAndFailedCloudDeleteOrder() = runBlocking {
        val key = SyncCrypto.newLibraryKey()
        val cloud = cloudHub(key)
        cloud.devices += FakeSyncHub.FakeDevice("second-device", "Tablet")
        val recipeId = recipes.createRecipe(generatedRecipe())
        engine.link(HubKind.Cloud, cloud.baseUrl, cloud.token, key)
        assertTrue(engine.syncNow() is SyncRunResult.Success)
        val all = engine.delete(DeleteScope.All)
        assertTrue(all is DeleteResult.Done)
        assertEquals("Cloud account and this device's recipes deleted.", (all as DeleteResult.Done).message)
        assertNull(engine.linkState())
        assertNull(db.recipeDao().find(recipeId))
        assertTrue(db.syncDao().allDocs().isEmpty())
        assertEquals(1, cloud.accountDeleteCalls.get())

        // Failed DELETE /v1/account changes nothing locally.
        val cloud2 = cloudHub(SyncCrypto.newLibraryKey())
        cloud2.devices += FakeSyncHub.FakeDevice("second-device", "Tablet")
        val recipe2 = recipes.createRecipe(generatedRecipe(title = "Still here"))
        engine.link(HubKind.Cloud, cloud2.baseUrl, cloud2.token, SyncCrypto.newLibraryKey())
        cloud2.shutdown()
        val failed = engine.delete(DeleteScope.Cloud)
        assertTrue(failed is DeleteResult.Failed)
        assertEquals("Couldn't reach the cloud. Nothing was deleted.", (failed as DeleteResult.Failed).message)
        assertNotNull(engine.linkState())
        assertNotNull(db.recipeDao().find(recipe2))
    }

    @Test
    fun passphraseWrapsTheLibraryKeyOnTheHub() = runBlocking {
        val key = SyncCrypto.newLibraryKey()
        val cloud = cloudHub(key)
        engine.link(HubKind.Cloud, cloud.baseUrl, cloud.token, key)
        engine.setPassphrase("hunter2 passphrase")
        assertTrue(engine.linkState()?.hasPassphrase == true)
        val wrapped = cloud.wrappedKey as? JsonObject ?: error("no wrapped key stored")
        val parsed = WrappedKey(
            alg = wrapped["alg"]?.jsonPrimitive?.content ?: "",
            salt = wrapped["salt"]?.jsonPrimitive?.content ?: "",
            m = wrapped["m"]?.jsonPrimitive?.content?.toInt() ?: 0,
            t = wrapped["t"]?.jsonPrimitive?.content?.toInt() ?: 0,
            p = wrapped["p"]?.jsonPrimitive?.content?.toInt() ?: 0,
            nonce = wrapped["nonce"]?.jsonPrimitive?.content ?: "",
            ct = wrapped["ct"]?.jsonPrimitive?.content ?: "",
        )
        assertArrayEquals(key, SyncCrypto.unwrapKey(parsed, "hunter2 passphrase"))
    }

    companion object {
        private const val JVM_CURRENT_DEVICE = "this-device"
    }
}
