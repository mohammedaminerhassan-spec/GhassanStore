package com.example.core.security

import com.example.core.di.TokenRefreshLock

/**
 * Process-lifetime token cache and the SINGLE WRITER for token persistence
 * (F-17/F-18/F-19).
 *
 * All token-pair writes must go through here so they serialize on
 * [TokenRefreshLock.syncLock] with the OkHttp authenticator's refresh path:
 * a login write racing a refresh rotation previously could clobber the
 * access/refresh pair into a mismatched set. Memory is updated FIRST,
 * unconditionally, so a successful server rotation is never discarded just
 * because the disk/Keystore put failed (F-17).
 *
 * NOTE (coordination): AuthStore login persistence is owned by shard G —
 * G must route its `putString(KEY_AUTH_TOKEN/KEY_REFRESH_TOKEN/KEY_USER_ID)`
 * calls through [setTokenPair]/[setUserId] instead of writing SecureStorage
 * directly.
 */
object TokenStore {
    @Volatile private var secureStorage: com.example.core.security.SecureStorage? = null
    // Process-lifetime access-token cache (H6): the OkHttp interceptor and
    // authenticator read this on every request. Without it, a single flaky
    // Keystore put during refresh rotation left the stale token on disk and
    // every subsequent request re-401ed and re-refreshed with the newest
    // rotated refresh token — a rotation loop against the backend.
    @Volatile private var memoryToken: String? = null
    @Volatile private var memoryUserId: String? = null
    fun bind(store: com.example.core.security.SecureStorage) {
        secureStorage = store
    }
    fun isBound(): Boolean = secureStorage != null
    /** Memory-only update: no disk, no lock. Safe to call while holding syncLock. */
    fun cacheToken(token: String?) {
        memoryToken = token?.takeIf { it.isNotBlank() }
    }
    fun setToken(token: String) {
        memoryToken = token.takeIf { it.isNotBlank() }
        // Writing a critical key throws SecureStorageUnavailableException when
        // the Android Keystore is unavailable. Token persistence is best effort;
        // it must never take down login or a token refresh. The in-memory copy
        // above keeps the live session working even if this put fails.
        synchronized(TokenRefreshLock.syncLock) {
            runCatching {
                secureStorage?.putString(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN, token)
            }.onFailure { android.util.Log.w("TokenStore", "could not persist token: ${it.message}") }
        }
    }
    /**
     * Persist an access/refresh pair atomically w.r.t. the refresh path.
     * Memory is updated first (inside the lock) so the fresh access token is
     * usable immediately even if persistence fails. Returns true when at
     * least the access token (or, if a refresh token was supplied, either
     * half) reached disk.
     */
    fun setTokenPair(accessToken: String, refreshToken: String?): Boolean =
        synchronized(TokenRefreshLock.syncLock) {
            cacheToken(accessToken)
            val accessStored = runCatching {
                secureStorage?.putString(
                    com.example.core.security.SecureStorage.KEY_AUTH_TOKEN, accessToken
                )
            }.isSuccess && secureStorage != null
            val refreshStored = if (!refreshToken.isNullOrBlank()) {
                runCatching {
                    secureStorage?.putString(
                        com.example.core.security.SecureStorage.KEY_REFRESH_TOKEN, refreshToken
                    )
                }.isSuccess && secureStorage != null
            } else false
            if (!refreshToken.isNullOrBlank()) accessStored || refreshStored else accessStored
        }
    /**
     * Persist a rotated refresh token without touching the access token.
     * Used when a refresh succeeds but another writer (login) already stored
     * a newer access token: the rotated refresh token must not be discarded
     * (F-17), or the stored credential dies with the server-side rotation.
     */
    fun persistRefreshToken(refreshToken: String): Boolean =
        synchronized(TokenRefreshLock.syncLock) {
            runCatching {
                secureStorage?.putString(
                    com.example.core.security.SecureStorage.KEY_REFRESH_TOKEN, refreshToken
                )
            }.isSuccess && secureStorage != null
        }
    fun getToken(): String? {
        memoryToken?.takeIf { it.isNotBlank() }?.let { return it }
        val stored = secureStorage?.getString(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN)
        if (!stored.isNullOrBlank()) memoryToken = stored
        return stored
    }
    fun setUserId(userId: String?) {
        memoryUserId = userId?.takeIf { it.isNotBlank() }
        if (userId.isNullOrBlank()) return
        synchronized(TokenRefreshLock.syncLock) {
            runCatching {
                secureStorage?.putString(com.example.core.security.SecureStorage.KEY_USER_ID, userId)
            }.onFailure { android.util.Log.w("TokenStore", "could not persist user id: ${it.message}") }
        }
    }
    fun getUserId(): String? {
        memoryUserId?.takeIf { it.isNotBlank() }?.let { return it }
        val stored = secureStorage?.getString(com.example.core.security.SecureStorage.KEY_USER_ID)
        if (!stored.isNullOrBlank()) memoryUserId = stored
        return stored
    }
    fun clearToken() {
        memoryToken = null
        memoryUserId = null
        try {
            secureStorage?.remove(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN)
        } catch (_: Exception) {}
    }
    fun clearUserId() {
        memoryUserId = null
        try {
            secureStorage?.remove(com.example.core.security.SecureStorage.KEY_USER_ID)
        } catch (_: Exception) {}
    }
}
