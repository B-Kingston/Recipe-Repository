package com.reciperepository.app.sync

import java.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SyncClientTest {

    @Test
    fun selfHostedPairLoginAndDeviceRoutes() = runBlocking {
        val hub = FakeSyncHub(cloud = false)
        try {
            val http = OkHttpClient()
            val anon = SyncClient(http, hub.baseUrl, HubKind.Server)
            val token = anon.pair(hub.pairCode, "Pixel")
            assertEquals(hub.token, token)
            val authed = SyncClient(http, hub.baseUrl, HubKind.Server, token)
            val devices = authed.devices()
            assertTrue(devices.any { it.name == "Pixel" })
            assertTrue(devices.any { it.current })
            val account = authed.account()
            assertTrue(account.devices >= 1)
            assertTrue(account.hasPassphrase)
            authed.deleteDevice(devices.first().id)
            authed.deleteThisDevice()

            val loginToken = anon.login("cook", "secret", "Tablet")
            val second = SyncClient(http, hub.baseUrl, HubKind.Server, loginToken)
            assertNotNull(second.account())

            try {
                anon.pair("WRONGCODE!", "Pixel")
                fail("a wrong pairing code was accepted")
            } catch (e: SyncException.Http) {
                assertEquals(401, e.status)
                assertEquals("bad_code", e.code)
            }
        } finally {
            hub.shutdown()
        }
    }

    @Test
    fun cloudAuthKeyAndAccountDeletionRoutes() = runBlocking {
        val key = SyncCrypto.newLibraryKey()
        val hub = FakeSyncHub(cloud = true, cloudKey = key)
        try {
            val http = OkHttpClient()
            val anon = SyncClient(http, hub.baseUrl, HubKind.Cloud)
            anon.authStart("cook@example.com")
            val verified = anon.authVerify("cook@example.com", "12345678", "Phone")
            assertEquals(hub.token, verified.token)
            val authed = SyncClient(http, hub.baseUrl, HubKind.Cloud, verified.token)
            assertNull(authed.getKey())
            val wrapped = SyncCrypto.wrapKey(key, "passphrase")
            authed.putKey(wrapped)
            val stored = authed.getKey() ?: error("wrapped key missing")
            assertEquals(wrapped.alg, stored.alg)
            assertEquals(wrapped.m, stored.m)
            assertEquals(wrapped.t, stored.t)
            assertEquals(wrapped.p, stored.p)
            assertArrayEquals(Base64.getDecoder().decode(wrapped.salt), Base64.getDecoder().decode(stored.salt))
            assertNotNull(authed.account())
            authed.deleteAccount()
            try {
                authed.account()
                fail("a deleted account answered")
            } catch (e: SyncException.Http) {
                assertEquals(410, e.status)
                assertEquals("account_deleted", e.code)
            }
        } finally {
            hub.shutdown()
        }
    }

    @Test
    fun wrongCloudCodeIsBadCode() = runBlocking {
        val hub = FakeSyncHub(cloud = true)
        try {
            val client = SyncClient(OkHttpClient(), hub.baseUrl, HubKind.Cloud)
            try {
                client.authVerify("cook@example.com", "00000000", "Phone")
                fail("a wrong sign-in code was accepted")
            } catch (e: SyncException.Http) {
                assertEquals(401, e.status)
                assertEquals("bad_code", e.code)
            }
        } finally {
            hub.shutdown()
        }
    }
}
