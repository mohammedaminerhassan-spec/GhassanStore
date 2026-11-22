package com.example.data.ai.remote
import android.content.Context
object TokenStore {
    @Volatile private var secureStorage: com.example.core.security.SecureStorage? = null
    fun init(context: Context) {
    }
    fun bind(store: com.example.core.security.SecureStorage) {
        secureStorage = store
    }
    fun isBound(): Boolean = secureStorage != null
    fun setToken(token: String) {
        // Writing a critical key throws SecureStorageUnavailableException when
        // the Android Keystore is unavailable. Token persistence is best effort;
        // it must never take down login or a token refresh.
        runCatching {
            secureStorage?.putString(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN, token)
        }.onFailure { android.util.Log.w("TokenStore", "could not persist token: ${it.message}") }
    }
    fun getToken(): String? {
        return secureStorage?.getString(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN)
    }
    fun clearToken() {
        try {
            secureStorage?.remove(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN)
        } catch (_: Exception) {}
    }
}
