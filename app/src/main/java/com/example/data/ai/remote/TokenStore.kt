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
        secureStorage?.putString(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN, token)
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
