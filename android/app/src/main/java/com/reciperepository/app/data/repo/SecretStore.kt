package com.reciperepository.app.data.repo

import android.content.Context
import android.content.SharedPreferences
import com.google.crypto.tink.Aead
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.AeadKeyTemplates
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.security.GeneralSecurityException
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Every secret the app keeps: endpoint API keys by endpoint id, the web search
 * key by provider, and the two subscription credentials as JSON. Values are
 * AEAD-encrypted with a Keystore-backed key and stored only as ciphertext in a
 * private preferences file; nothing here is ever logged.
 */
class SecretStore(
    private val prefs: SharedPreferences,
    private val aead: Aead,
) {

    fun get(key: String): String? {
        val stored = prefs.getString(key, null) ?: return null
        return try {
            val plain = aead.decrypt(Base64.getDecoder().decode(stored), key.toByteArray())
            String(plain, Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            // A ciphertext this key cannot open is no usable secret: treat it as
            // absent so Settings offers to reconnect rather than crashing.
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    suspend fun put(key: String, value: String) = withContext(Dispatchers.IO) {
        val cipher = aead.encrypt(value.toByteArray(), key.toByteArray())
        save(key, Base64.getEncoder().encodeToString(cipher))
    }

    suspend fun delete(key: String) = withContext(Dispatchers.IO) {
        save(key, null)
    }

    fun apiKey(endpointId: String): String? = get("endpoint:$endpointId")

    suspend fun putApiKey(endpointId: String, key: String) = put("endpoint:$endpointId", key)

    suspend fun deleteApiKey(endpointId: String) = delete("endpoint:$endpointId")

    fun webSearchKey(provider: String): String? = get("websearch:$provider")

    suspend fun putWebSearchKey(provider: String, key: String) = put("websearch:$provider", key)

    suspend fun deleteWebSearchKey(provider: String) = delete("websearch:$provider")

    fun codexCredential(): String? = get(CODEX_CREDENTIAL)

    suspend fun putCodexCredential(json: String) = put(CODEX_CREDENTIAL, json)

    suspend fun deleteCodexCredential() = delete(CODEX_CREDENTIAL)

    fun claudeCredential(): String? = get(CLAUDE_CREDENTIAL)

    suspend fun putClaudeCredential(json: String) = put(CLAUDE_CREDENTIAL, json)

    suspend fun deleteClaudeCredential() = delete(CLAUDE_CREDENTIAL)

    /** A synchronous commit, so a rotated refresh token survives the process
     *  dying right after the call. */
    private fun save(key: String, value: String?) {
        val editor = prefs.edit()
        if (value == null) editor.remove(key) else editor.putString(key, value)
        if (!editor.commit()) throw IllegalStateException("The secret could not be saved.")
    }

    companion object {
        private const val CODEX_CREDENTIAL = "credential:openai-codex"
        private const val CLAUDE_CREDENTIAL = "credential:anthropic"
        private const val MASTER_KEY_URI = "android-keystore://recipe-secrets-master"

        fun create(context: Context): SecretStore {
            // Tink resolves AES-GCM through its registry; nothing else registers it.
            AeadConfig.register()
            val keyset = AndroidKeysetManager.Builder()
                .withSharedPref(context, "recipe-secrets-keyset", "recipe-secrets-keystore")
                .withKeyTemplate(AeadKeyTemplates.AES256_GCM)
                .withMasterKeyUri(MASTER_KEY_URI)
                .build()
                .keysetHandle
            val aead = keyset.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
            val prefs = context.getSharedPreferences("recipe-secrets", Context.MODE_PRIVATE)
            return SecretStore(prefs, aead)
        }
    }
}

/**
 * The tail of a stored API key, for display only (main.rs mask_key). Keys
 * shorter than 8 characters show no tail at all, so a short key can never
 * leak in full.
 */
fun maskKey(key: String): String {
    val count = key.codePointCount(0, key.length)
    if (count < 8) return "••••"
    val tail = key.substring(key.offsetByCodePoints(key.length, -4))
    return "••••$tail"
}

/** Longest API key accepted, in bytes. */
private const val MAX_API_KEY_BYTES = 4096

/**
 * Whether a pasted key can be one: it goes into an HTTP header, so only
 * printable ASCII without spaces is a key at all (main.rs header_safe_key).
 */
fun headerSafeKey(key: String): Boolean =
    key.toByteArray(Charsets.UTF_8).size <= MAX_API_KEY_BYTES &&
        key.all { it in '!'..'~' }
