package com.reciperepository.app.ui.sync

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.sync.FakeSyncHub
import com.reciperepository.app.sync.HubKind
import com.reciperepository.app.sync.SyncEngine
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncViewModelTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var images: ImageStore
    private lateinit var secrets: SecretStore
    private lateinit var recipes: RecipeRepository
    private lateinit var engine: SyncEngine
    private val hubs = ArrayList<FakeSyncHub>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = testDatabase(context)
        images = testImages(context)
        secrets = TestSecrets.create(context)
        recipes = RecipeRepository(db, images)
        engine = SyncEngine(db, images, secrets, OkHttpClient())
    }

    @After
    fun tearDown() {
        hubs.forEach {
            try {
                it.shutdown()
            } catch (_: Exception) {
            }
        }
        db.close()
        com.reciperepository.app.data.clearImages(context)
    }

    private fun hub(cloud: Boolean = false, key: ByteArray? = null): FakeSyncHub =
        FakeSyncHub(cloud = cloud, cloudKey = key).also { hubs += it }

    private fun newViewModel(cloudHubUrl: String): SyncViewModel =
        SyncViewModel(engine, OkHttpClient(), secrets, cloudHubUrl, "Test phone")

    private fun await(timeoutMs: Long = 10_000, description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) {
                shadowOf(Looper.getMainLooper()).idle()
                return
            }
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("timed out waiting for $description", condition())
    }

    @Test
    fun serverQrLinkAndUnlinkKeepTheLocalLibrary() {
        val server = hub()
        val recipeId = runBlocking { recipes.createRecipe(generatedRecipe(title = "Local")) }
        val vm = newViewModel(server.baseUrl)
        vm.openQr(QrTarget.Hub)
        vm.onQrScanned("rrhub:1:${server.baseUrl}#${server.pairCode}")
        await(description = "server link") { vm.state.value.link?.hub == "server" && !vm.state.value.busy }
        val link = vm.state.value.link ?: error("not linked")
        assertEquals(HubKind.Server.wire, link.hub)
        assertEquals(server.baseUrl, link.hubUrl)
        assertNotNull(runBlocking { db.syncDao().linkState() })
        assertTrue(runBlocking { db.recipeDao().find(recipeId) } != null)
        assertNotNull("the local recipe was pushed on link", runBlocking { server.plainBody(recipeId) })

        vm.unlink()
        await(description = "unlink") { vm.state.value.link == null && !vm.state.value.busy }
        assertNull(runBlocking { engine.linkState() })
        assertNotNull(runBlocking { db.recipeDao().find(recipeId) })
        assertEquals("Unlinked. Recipes on this device are kept.", vm.state.value.message)
    }

    @Test
    fun serverSignInLinksAndKeepsTheAddress() {
        val server = hub()
        val vm = newViewModel(server.baseUrl)
        vm.selectMode(SyncSetupMode.Server)
        vm.serverAddress.edit { replace(0, length, server.baseUrl) }
        vm.serverUsername.edit { replace(0, length, "cook") }
        vm.serverPassword.edit { replace(0, length, "secret") }
        vm.signInServer()
        await(description = "server sign-in") { vm.state.value.link?.hub == "server" && !vm.state.value.busy }
        assertEquals("Linked to My server.", vm.state.value.message)
        assertEquals(server.baseUrl, vm.state.value.link?.hubUrl)
        assertTrue(server.requests.any { it.method == "POST" && it.path == "/v1/login" })
    }

    @Test
    fun serverAddressNormalisationHonoursToggleAndExplicitScheme() {
        assertEquals("https://minibuntu:3000", normaliseServerUrl("minibuntu:3000", useHttps = true))
        assertEquals("http://minibuntu:3000", normaliseServerUrl("minibuntu:3000", useHttps = false))
        assertEquals("http://minibuntu:3000", normaliseServerUrl("http://minibuntu:3000/", useHttps = true))
        assertEquals(
            "https://recipes.example/base",
            normaliseServerUrl(" https://recipes.example/base/ ", useHttps = false),
        )
        assertNull(normaliseServerUrl("ftp://recipes.example", useHttps = true))
        assertNull(normaliseServerUrl("", useHttps = true))
    }

    @Test
    fun serverCodeLinkNormalisesBareHostnameAndShowsPairingErrors() {
        val server = hub()
        val vm = newViewModel("")
        vm.selectMode(SyncSetupMode.Server)
        val bare = server.baseUrl.removePrefix("http://")
        vm.serverAddress.edit { replace(0, length, bare) }
        vm.setServerUseHttps(false)
        vm.updateServerCode("0000")
        vm.linkWithCode()
        await(description = "bad code error") {
            !vm.state.value.busy && vm.state.value.message?.startsWith("That code is wrong") == true
        }
        assertEquals(
            "That code is wrong or has expired. Make a new one in Settings → Devices on the server.",
            vm.state.value.message,
        )
        assertNull(vm.state.value.link)

        server.pairRateLimited = true
        vm.updateServerCode("1234")
        vm.linkWithCode()
        await(description = "rate limited error") {
            !vm.state.value.busy && vm.state.value.message == "Too many tries. Wait a few minutes."
        }
        server.pairRateLimited = false
        vm.linkWithCode()
        await(description = "code link") {
            vm.state.value.link?.hub == "server" && !vm.state.value.busy
        }
        assertEquals(server.baseUrl, vm.state.value.link?.hubUrl)
        assertEquals("Linked to My server.", vm.state.value.message)
        assertEquals("", vm.state.value.serverCode)
        assertTrue(server.requests.any { it.method == "POST" && it.path == "/v1/pair" })
    }

    @Test
    fun cloudEmailCodeAndNewLibraryLink() {
        val cloud = hub(cloud = true)
        val vm = newViewModel(cloud.baseUrl)
        vm.selectMode(SyncSetupMode.Cloud)
        vm.cloudEmail.edit { replace(0, length, "cook@example.com") }
        vm.sendCode()
        await(description = "code step") { vm.state.value.cloudStep == CloudStep.Code }
        vm.cloudCode.edit { replace(0, length, "12345678") }
        vm.verifyCode()
        await(description = "new library step") { vm.state.value.cloudStep == CloudStep.NewLibrary }
        vm.createCloudLibrary()
        await(description = "cloud link") { vm.state.value.link?.hub == "cloud" && !vm.state.value.busy }
        assertEquals("Cloud sync is on.", vm.state.value.message)
        assertEquals("cook@example.com", vm.state.value.signedInAs)
        assertEquals("cook@example.com", secrets.get(SyncEngine.EMAIL_SECRET))
        assertNotNull(secrets.get(SyncEngine.KEY_SECRET))
        assertNotNull(secrets.get(SyncEngine.TOKEN_SECRET))
        val key = runBlocking { engine.keyQrPayload() }
        assertNotNull(key)
        assertTrue(key!!.startsWith("rrkey:1:"))
    }
}
