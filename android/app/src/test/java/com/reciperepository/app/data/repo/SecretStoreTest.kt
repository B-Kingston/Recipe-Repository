package com.reciperepository.app.data.repo

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.TestSecrets
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SecretStoreTest {

    private lateinit var prefs: SharedPreferences
    private lateinit var store: SecretStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        store = TestSecrets.create(context)
        prefs = context.getSharedPreferences(TestSecrets.PREFS_NAME, Context.MODE_PRIVATE)
    }

    @Test
    fun everySecretKindRoundTripsAndOnlyCiphertextIsStored() = runBlocking {
        store.putApiKey("endpoint-1", "sk-endpoint-secret")
        store.putWebSearchKey("brave", "brave-secret-key")
        store.putCodexCredential("""{"type":"oauth","access":"codex-access"}""")
        store.putClaudeCredential("""{"type":"oauth","access":"claude-access"}""")

        assertEquals("sk-endpoint-secret", store.apiKey("endpoint-1"))
        assertEquals("brave-secret-key", store.webSearchKey("brave"))
        assertEquals("""{"type":"oauth","access":"codex-access"}""", store.codexCredential())
        assertEquals("""{"type":"oauth","access":"claude-access"}""", store.claudeCredential())
        assertNull(store.apiKey("endpoint-2"))
        assertNull(store.webSearchKey("exa"))

        val stored = prefs.all.values.filterIsInstance<String>().joinToString("\n")
        for (secret in listOf("sk-endpoint-secret", "brave-secret-key", "codex-access", "claude-access")) {
            assertFalse("plaintext $secret leaked", stored.contains(secret))
        }

        store.deleteApiKey("endpoint-1")
        store.deleteWebSearchKey("brave")
        store.deleteCodexCredential()
        store.deleteClaudeCredential()
        assertNull(store.apiKey("endpoint-1"))
        assertNull(store.webSearchKey("brave"))
        assertNull(store.codexCredential())
        assertNull(store.claudeCredential())
    }

    @Test
    fun tamperedCiphertextReadsAsAbsent() = runBlocking {
        store.putApiKey("endpoint-1", "sk-endpoint-secret")
        prefs.edit()
            .putString("endpoint:endpoint-1", Base64.getEncoder().encodeToString(ByteArray(24)))
            .commit()
        assertNull(store.apiKey("endpoint-1"))
    }

    @Test
    fun keysAreMaskedAndHeaderCheckedAsOnTheServer() {
        assertEquals("••••", maskKey(""))
        assertEquals("••••", maskKey("1234567"))
        assertEquals("••••5678", maskKey("12345678"))
        assertEquals("••••ghij", maskKey("sk-abcdefghij"))

        assertTrue(headerSafeKey("sk-abc_123-XYZ"))
        assertTrue(headerSafeKey(""))
        assertFalse(headerSafeKey("key with spaces"))
        assertFalse(headerSafeKey("line\nbreak"))
        assertFalse(headerSafeKey("héllo"))
        assertFalse(headerSafeKey("x".repeat(4097)))
        assertTrue(headerSafeKey("x".repeat(4096)))
    }
}
