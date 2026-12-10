package com.example.data.ai.remote
object TokenStore {
    @Volatile private var secureStorage: com.example.core.security.SecureStorage? = null
    // Process-lifetime access-token cache (H6): the OkHttp interceptor and
    // authenticator read this on every request. Without it, a single flaky
    // Keystore put during refresh rotation left the stale token on disk and
    // every subsequent request re-401ed and re-refreshed with the newest
    // rotated refresh token — a rotation loop against the backend.
    @Volatile private var memoryToken: String? = null
    fun bind(store: com.example.core.security.SecureStorage) {
        secureStorage = store
    }
    fun isBound(): Boolean = secureStorage != null
    fun setToken(token: String) {
        memoryToken = token.takeIf { it.isNotBlank() }
        // Writing a critical key throws SecureStorageUnavailableException when
        // the Android Keystore is unavailable. Token persistence is best effort;
        // it must never take down login or a token refresh. The in-memory copy
        // above keeps the live session working even if this put fails.
        runCatching {
            secureStorage?.putString(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN, token)
        }.onFailure { android.util.Log.w("TokenStore", "could not persist token: ${it.message}") }
    }
    fun getToken(): String? {
        memoryToken?.takeIf { it.isNotBlank() }?.let { return it }
        val stored = secureStorage?.getString(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN)
        if (!stored.isNullOrBlank()) memoryToken = stored
        return stored
    }
    fun clearToken() {
        memoryToken = null
        try {
            secureStorage?.remove(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN)
        } catch (_: Exception) {}
    }
}
