package com.reciperepository.app.sync

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

/**
 * Client-side sync cryptography from sync/SCHEMA.md: AES-256-GCM document and
 * blob envelopes, sha256 (self-hosted) and HMAC-SHA256 (cloud) blob ids, and
 * the Argon2id-wrapped library key. AES-GCM is javax.crypto; Argon2id comes
 * from BouncyCastle's maintained `bcprov-jdk18on` Argon2BytesGenerator (pure
 * Java, works on Android without native libraries or SDK-version gaps).
 */
object SyncCrypto {
    const val LIBRARY_KEY_BYTES = 32
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val SALT_BYTES = 16
    private const val WRAP_ALG = "argon2id-aes256gcm"
    private val WRAP_AAD = "recipe-repository-key-v1".toByteArray(Charsets.UTF_8)
    private const val DEFAULT_M = 65536
    private const val DEFAULT_T = 3
    private const val DEFAULT_P = 1

    private val random = SecureRandom()

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    fun newLibraryKey(): ByteArray = randomBytes(LIBRARY_KEY_BYTES)

    // ---- AES-256-GCM ----

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray): Cipher {
        require(key.size == 32) { "AES-256 needs a 32-byte key" }
        require(nonce.size == NONCE_BYTES) { "GCM needs a 12-byte nonce" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        return cipher
    }

    /** Returns `nonce(12) || ciphertext || tag(16)` with [aad] bound. */
    fun seal(key: ByteArray, plaintext: ByteArray, aad: ByteArray, nonce: ByteArray = randomBytes(NONCE_BYTES)): ByteArray {
        val cipher = cipher(Cipher.ENCRYPT_MODE, key, nonce)
        cipher.updateAAD(aad)
        val body = cipher.doFinal(plaintext)
        return nonce + body
    }

    fun open(key: ByteArray, envelope: ByteArray, aad: ByteArray): ByteArray {
        require(envelope.size >= NONCE_BYTES + TAG_BITS / 8) { "ciphertext is too short" }
        val nonce = envelope.copyOfRange(0, NONCE_BYTES)
        val body = envelope.copyOfRange(NONCE_BYTES, envelope.size)
        val cipher = cipher(Cipher.DECRYPT_MODE, key, nonce)
        cipher.updateAAD(aad)
        return cipher.doFinal(body)
    }

    fun sealDocumentBody(libraryKey: ByteArray, docId: String, kind: String, json: ByteArray): String {
        val sealed = seal(libraryKey, json, "$docId|$kind".toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(sealed)
    }

    fun openDocumentBody(libraryKey: ByteArray, docId: String, kind: String, encoded: String): ByteArray {
        val sealed = Base64.getDecoder().decode(encoded)
        return open(libraryKey, sealed, "$docId|$kind".toByteArray(Charsets.UTF_8))
    }

    fun sealBlob(libraryKey: ByteArray, blobId: String, jpeg: ByteArray): ByteArray =
        seal(libraryKey, jpeg, blobId.toByteArray(Charsets.UTF_8))

    fun openBlob(libraryKey: ByteArray, blobId: String, encrypted: ByteArray): ByteArray =
        open(libraryKey, encrypted, blobId.toByteArray(Charsets.UTF_8))

    // ---- hashes and ids ----

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    fun hmacSha256Hex(key: ByteArray, bytes: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(bytes).toHex()
    }

    fun blobId(hub: HubKind, libraryKey: ByteArray?, jpeg: ByteArray): String = when (hub) {
        HubKind.Server -> sha256Hex(jpeg)
        HubKind.Cloud -> hmacSha256Hex(
            libraryKey ?: throw IllegalArgumentException("cloud blobs need the library key"),
            jpeg,
        )
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    // ---- Argon2id wrapped key ----

    fun deriveKek(
        passphrase: String,
        salt: ByteArray,
        m: Int = DEFAULT_M,
        t: Int = DEFAULT_T,
        p: Int = DEFAULT_P,
    ): ByteArray {
        require(salt.size == SALT_BYTES) { "salt must be 16 bytes" }
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withIterations(t)
            .withMemoryAsKB(m)
            .withParallelism(p)
            .build()
        val generator = Argon2BytesGenerator()
        generator.init(params)
        val out = ByteArray(LIBRARY_KEY_BYTES)
        generator.generateBytes(passphrase.toByteArray(Charsets.UTF_8), out)
        return out
    }

    fun wrapKey(
        libraryKey: ByteArray,
        passphrase: String,
        m: Int = DEFAULT_M,
        t: Int = DEFAULT_T,
        p: Int = DEFAULT_P,
    ): WrappedKey {
        require(libraryKey.size == LIBRARY_KEY_BYTES) { "library key must be 32 bytes" }
        val salt = randomBytes(SALT_BYTES)
        val nonce = randomBytes(NONCE_BYTES)
        val kek = deriveKek(passphrase, salt, m, t, p)
        val cipher = cipher(Cipher.ENCRYPT_MODE, kek, nonce)
        cipher.updateAAD(WRAP_AAD)
        val ct = cipher.doFinal(libraryKey)
        val encoder = Base64.getEncoder()
        return WrappedKey(
            alg = WRAP_ALG,
            salt = encoder.encodeToString(salt),
            m = m,
            t = t,
            p = p,
            nonce = encoder.encodeToString(nonce),
            ct = encoder.encodeToString(ct),
        )
    }

    fun unwrapKey(wrapped: WrappedKey, passphrase: String): ByteArray {
        require(wrapped.alg == WRAP_ALG) { "unsupported wrapped key algorithm" }
        val decoder = Base64.getDecoder()
        val salt = decoder.decode(wrapped.salt)
        val nonce = decoder.decode(wrapped.nonce)
        val ct = decoder.decode(wrapped.ct)
        val kek = deriveKek(passphrase, salt, wrapped.m, wrapped.t, wrapped.p)
        val cipher = cipher(Cipher.DECRYPT_MODE, kek, nonce)
        cipher.updateAAD(WRAP_AAD)
        val key = cipher.doFinal(ct)
        require(key.size == LIBRARY_KEY_BYTES) { "unwrapped key has the wrong size" }
        return key
    }

    // ---- QR payloads ----

    fun encodeKeyQr(libraryKey: ByteArray): String =
        "rrkey:1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(libraryKey)

    fun parseKeyQr(text: String): ByteArray? {
        val prefix = "rrkey:1:"
        if (!text.startsWith(prefix)) return null
        val key = runCatching {
            Base64.getUrlDecoder().decode(text.removePrefix(prefix).trim())
        }.getOrNull() ?: return null
        return key.takeIf { it.size == LIBRARY_KEY_BYTES }
    }

    fun encodeHubQr(baseUrl: String, code: String): String = "rrhub:1:$baseUrl#$code"

    /** Parses `rrhub:1:<base URL>#<code>`; returns base URL and code. */
    fun parseHubQr(text: String): Pair<String, String>? {
        val prefix = "rrhub:1:"
        if (!text.startsWith(prefix)) return null
        val rest = text.removePrefix(prefix).trim()
        val hash = rest.lastIndexOf('#')
        if (hash <= 0) return null
        val baseUrl = rest.substring(0, hash).trimEnd('/')
        val code = rest.substring(hash + 1).trim()
        if (baseUrl.isEmpty() || code.isEmpty()) return null
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) return null
        return baseUrl to code
    }
}
