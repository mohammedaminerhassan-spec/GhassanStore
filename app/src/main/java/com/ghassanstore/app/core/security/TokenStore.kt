package com.ghassanstore.app.core.security

import com.ghassanstore.app.core.di.TokenRefreshLock
object TokenStore {
    @Volatile private var secureStorage: com.ghassanstore.app.core.security.SecureStorage? = null
    @Volatile private var memoryToken: String? = null
    @Volatile private var memoryUserId: String? = null
    fun bind(store: com.ghassanstore.app.core.security.SecureStorage) {
        secureStorage = store
    }
    fun isBound(): Boolean = secureStorage != null
    fun cacheToken(token: String?) {
        memoryToken = token?.takeIf { it.isNotBlank() }
    }
    fun setToken(token: String) {
        memoryToken = token.takeIf { it.isNotBlank() }
        synchronized(TokenRefreshLock.syncLock) {
            runCatching {
                secureStorage?.putString(com.ghassanstore.app.core.security.SecureStorage.KEY_AUTH_TOKEN, token)
            }.onFailure { android.util.Log.w("TokenStore", "could not persist token: ${it.message}") }
        }
    }
    fun setTokenPair(accessToken: String, refreshToken: String?): Boolean =
        synchronized(TokenRefreshLock.syncLock) {
            cacheToken(accessToken)
            val accessStored = runCatching {
                secureStorage?.putString(
                    com.ghassanstore.app.core.security.SecureStorage.KEY_AUTH_TOKEN, accessToken
                )
            }.isSuccess && secureStorage != null
            val refreshStored = if (!refreshToken.isNullOrBlank()) {
                runCatching {
                    secureStorage?.putString(
                        com.ghassanstore.app.core.security.SecureStorage.KEY_REFRESH_TOKEN, refreshToken
                    )
                }.isSuccess && secureStorage != null
            } else false
            if (!refreshToken.isNullOrBlank()) accessStored && refreshStored else accessStored
        }
    fun persistRefreshToken(refreshToken: String): Boolean =
        synchronized(TokenRefreshLock.syncLock) {
            runCatching {
                secureStorage?.putString(
                    com.ghassanstore.app.core.security.SecureStorage.KEY_REFRESH_TOKEN, refreshToken
                )
            }.isSuccess && secureStorage != null
        }
    fun getToken(): String? {
        memoryToken?.takeIf { it.isNotBlank() }?.let { return it }
        val stored = secureStorage?.getString(com.ghassanstore.app.core.security.SecureStorage.KEY_AUTH_TOKEN)
        if (!stored.isNullOrBlank()) memoryToken = stored
        return stored
    }
    fun setUserId(userId: String?) {
        memoryUserId = userId?.takeIf { it.isNotBlank() }
        if (userId.isNullOrBlank()) {
            synchronized(TokenRefreshLock.syncLock) {
                runCatching {
                    secureStorage?.remove(com.ghassanstore.app.core.security.SecureStorage.KEY_USER_ID)
                }.onFailure { android.util.Log.w("TokenStore", "could not remove user id: ${it.message}") }
            }
            return
        }
        synchronized(TokenRefreshLock.syncLock) {
            runCatching {
                secureStorage?.putString(com.ghassanstore.app.core.security.SecureStorage.KEY_USER_ID, userId)
            }.onFailure { android.util.Log.w("TokenStore", "could not persist user id: ${it.message}") }
        }
    }
    fun getUserId(): String? {
        memoryUserId?.takeIf { it.isNotBlank() }?.let { return it }
        val stored = secureStorage?.getString(com.ghassanstore.app.core.security.SecureStorage.KEY_USER_ID)
        if (!stored.isNullOrBlank()) memoryUserId = stored
        return stored
    }
    fun clearToken() {
        synchronized(TokenRefreshLock.syncLock) {
            memoryToken = null
            memoryUserId = null
            try {
                secureStorage?.remove(com.ghassanstore.app.core.security.SecureStorage.KEY_AUTH_TOKEN)
                secureStorage?.remove(com.ghassanstore.app.core.security.SecureStorage.KEY_REFRESH_TOKEN)
                secureStorage?.remove(com.ghassanstore.app.core.security.SecureStorage.KEY_USER_ID)
            } catch (_: Exception) {}
        }
    }
    fun clearUserId() {
        memoryUserId = null
        try {
            secureStorage?.remove(com.ghassanstore.app.core.security.SecureStorage.KEY_USER_ID)
        } catch (_: Exception) {}
    }
}
