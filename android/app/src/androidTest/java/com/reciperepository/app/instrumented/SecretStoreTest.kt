package com.reciperepository.app.instrumented

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.reciperepository.app.data.repo.SecretStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** SecretStore against the real Android Keystore, which Robolectric cannot provide. */
@RunWith(AndroidJUnit4::class)
class SecretStoreTest {

    @Test
    fun encryptsWithTheKeystoreAndKeepsTheKeysetAcrossInstances() = runBlocking {
        val context: Context = appContext
        val key = "endpoint:${UUID.randomUUID()}"
        val value = "sk-keystore-测试-🔑"
        val store = SecretStore.create(context)
        try {
            assertNull(store.get(key))
            store.put(key, value)
            assertEquals(value, store.get(key))

            val stored = context.getSharedPreferences("recipe-secrets", Context.MODE_PRIVATE)
            assertFalse(stored.all.values.contains(value))

            // A second create() loads the persisted keyset and Keystore master key.
            val reopened = SecretStore.create(context)
            assertEquals(value, reopened.get(key))
            reopened.delete(key)
            assertNull(reopened.get(key))
            assertNull(SecretStore.create(context).get(key))
        } finally {
            store.delete(key)
        }
    }
}
