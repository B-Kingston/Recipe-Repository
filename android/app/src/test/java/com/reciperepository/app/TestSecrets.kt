package com.reciperepository.app

import android.content.Context
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.AeadKeyTemplates
import com.reciperepository.app.data.repo.SecretStore

/** A SecretStore over a cleartext Tink keyset, for Robolectric tests (no Keystore). */
object TestSecrets {

    const val PREFS_NAME = "secret-store-test"

    @Suppress("DEPRECATION")
    fun create(context: Context): SecretStore {
        AeadConfig.register()
        val aead: Aead = KeysetHandle.generateNew(AeadKeyTemplates.AES256_GCM)
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        return SecretStore(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE), aead)
    }
}
