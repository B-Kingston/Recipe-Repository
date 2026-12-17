package com.reciperepository.app.sync

import java.util.Base64
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CryptoTest {

    @Test
    fun aesGcmRoundTripsAndBindsAad() {
        val key = ByteArray(32) { it.toByte() }
        val sealed = SyncCrypto.seal(key, "hello".toByteArray(), "aad".toByteArray())
        assertEquals(12 + 5 + 16, sealed.size)
        assertArrayEquals("hello".toByteArray(), SyncCrypto.open(key, sealed, "aad".toByteArray()))
        try {
            SyncCrypto.open(key, sealed, "other".toByteArray())
            fail("wrong AAD was accepted")
        } catch (_: AEADBadTagException) {
        }
    }

    @Test
    fun documentBodyEnvelopeBindsIdAndKind() {
        val key = SyncCrypto.newLibraryKey()
        val plaintext = """{"title":"Shakshuka"}""".toByteArray()
        val encoded = SyncCrypto.sealDocumentBody(key, "doc-1", "recipe", plaintext)
        val sealed = Base64.getDecoder().decode(encoded)
        assertEquals(12 + plaintext.size + 16, sealed.size)
        assertArrayEquals(
            plaintext,
            SyncCrypto.openDocumentBody(key, "doc-1", "recipe", encoded),
        )
        try {
            SyncCrypto.openDocumentBody(key, "doc-2", "recipe", encoded)
            fail("a body moved to another doc id was accepted")
        } catch (_: Exception) {
        }
        try {
            SyncCrypto.openDocumentBody(key, "doc-1", "note", encoded)
            fail("a body moved to another kind was accepted")
        } catch (_: Exception) {
        }
    }

    @Test
    fun blobIdsAreSha256ForServerAndHmacForCloud() {
        val jpeg = byteArrayOf(1, 2, 3, 4, 5)
        assertEquals(
            "7d38b5cd25a2baf85ad3bb5b9311383e91aa2d4f7f9efb8a3d4c1a4c1f2c7e67".length,
            SyncCrypto.sha256Hex(jpeg).length,
        )
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", SyncCrypto.sha256Hex("abc".toByteArray()))
        assertEquals(
            "f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8",
            SyncCrypto.hmacSha256Hex("key".toByteArray(), "The quick brown fox jumps over the lazy dog".toByteArray()),
        )
        val key = ByteArray(32) { 7 }
        val sha = SyncCrypto.blobId(HubKind.Server, null, jpeg)
        assertEquals(SyncCrypto.sha256Hex(jpeg), sha)
        val hmac = SyncCrypto.blobId(HubKind.Cloud, key, jpeg)
        assertEquals(SyncCrypto.hmacSha256Hex(key, jpeg), hmac)
        assertFalse(sha == hmac)
    }

    @Test
    fun cloudBlobUntrustedBytesRoundTripWithAad() {
        val key = SyncCrypto.newLibraryKey()
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x12, 0x34, 0xD9.toByte())
        val id = SyncCrypto.blobId(HubKind.Cloud, key, jpeg)
        val sealed = SyncCrypto.sealBlob(key, id, jpeg)
        assertArrayEquals(jpeg, SyncCrypto.openBlob(key, id, sealed))
        try {
            SyncCrypto.openBlob(key, "0".repeat(64), sealed)
            fail("blob opened under another id")
        } catch (_: Exception) {
        }
    }

    @Test
    fun wrappedKeyUsesArgon2idAesGcmAndRejectsWrongPassphrase() {
        val libraryKey = SyncCrypto.newLibraryKey()
        val wrapped = SyncCrypto.wrapKey(libraryKey, "correct horse battery staple")
        assertEquals("argon2id-aes256gcm", wrapped.alg)
        assertEquals(16, Base64.getDecoder().decode(wrapped.salt).size)
        assertEquals(12, Base64.getDecoder().decode(wrapped.nonce).size)
        assertEquals(48, Base64.getDecoder().decode(wrapped.ct).size)
        assertEquals(65536, wrapped.m)
        assertEquals(3, wrapped.t)
        assertEquals(1, wrapped.p)
        assertArrayEquals(libraryKey, SyncCrypto.unwrapKey(wrapped, "correct horse battery staple"))
        try {
            SyncCrypto.unwrapKey(wrapped, "wrong passphrase")
            fail("wrong passphrase unlocked the key")
        } catch (_: Exception) {
        }
    }

    @Test
    fun qrPayloadsParseAndRejectJunk() {
        val key = SyncCrypto.newLibraryKey()
        val payload = SyncCrypto.encodeKeyQr(key)
        assertTrue(payload.startsWith("rrkey:1:"))
        assertArrayEquals(key, SyncCrypto.parseKeyQr(payload))
        assertNull(SyncCrypto.parseKeyQr("rrhub:1:https://example.com#ABCDEFGHIJ"))
        val hub = SyncCrypto.encodeHubQr("https://recipes.example", "ABCDEFGHIJ")
        assertEquals("https://recipes.example" to "ABCDEFGHIJ", SyncCrypto.parseHubQr(hub))
        assertNull(SyncCrypto.parseHubQr("rrhub:1:ftp://example#ABCDEFGHIJ"))
        assertNull(SyncCrypto.parseHubQr("rrkey:1:${Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(31))}"))
    }
}
