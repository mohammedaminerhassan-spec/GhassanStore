package com.example.data.ai.remote

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Single-source-of-truth note: the network layer ([SecureStorage.KEY_AUTH_TOKEN])
 * is the canonical session store. This object is retained only as a thin
 * compatibility delegate so legacy call sites keep working without a second
 * encrypted file drifting out of sync (previously `ghassanstore_secure_tokens_new`
 * vs `ghassanstore_secure_prefs` held the same token independently).
 */
object TokenStore {
    @Volatile private var secureStorage: com.example.core.security.SecureStorage? = null

    fun init(context: Context) {
        // Kept for backward-compatible init call sites; the delegate binds lazily
        // via [bind] from Hilt-constructed components. No separate prefs file.
    }

    /** Bind the canonical store (called once from ShopRepository init). */
    fun bind(store: com.example.core.security.SecureStorage) {
        secureStorage = store
    }

    fun setToken(token: String) {
        secureStorage?.putString(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN, token)
    }

    fun getToken(): String? {
        return secureStorage?.getString(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN)
    }

    fun clearToken() {
        // No-op: session clearing is owned by ShopRepository.logout/wipeLocalData
        // which already removes KEY_AUTH_TOKEN from the canonical store.
    }
}
