package com.example.data.repository
import android.content.Context
import android.content.SharedPreferences
import com.example.core.security.SecureStorage
import com.example.core.security.StorageKeys
import com.example.data.database.MerchantEntity
import com.example.data.database.ShopDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
class SessionState(
    private val context: Context,
    private val shopDao: ShopDao,
    private val secureStorage: SecureStorage,
    val appScope: CoroutineScope,
    private val draftRepository: DraftRepository,
    private val engagementRepository: EngagementRepository,
    private val ordersRepository: OrdersRepository,
    private val chatWsClient: com.example.data.websocket.ChatWebSocketClient?
) {
    private val _currentUser = MutableStateFlow<MerchantEntity?>(null)
    val currentUser: StateFlow<MerchantEntity?> = _currentUser.asStateFlow()
    // True once the persisted session outcome is known (restore finished —
    // signed-in OR guest — or a login/logout transition happened). UI gates
    // its start destination on this instead of guessing from a still-null
    // currentUser (which flashed Login for returning users).
    private val _sessionResolved = MutableStateFlow(false)
    val sessionResolved: StateFlow<Boolean> = _sessionResolved.asStateFlow()
    // H5: liked-reels/reactions live ONLY in EngagementRepository (persisted).
    // The duplicate in-memory copies that used to live here diverged from it
    // and were lost on process death.
    @Volatile private var pendingLocalClear: Job? = null
    // G-01: clears are chained onto this job (never overwritten), and every
    // clear bumps the generation so applySession can tell its awaited clear
    // apart from a newer one instead of racing key removals.
    private val clearGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val ownerLock = Any()
    private fun enqueueClear(block: suspend () -> Unit): Job {
        val previous = pendingLocalClear
        val job = scope.launch(Dispatchers.IO) {
            try { previous?.join() } catch (_: Exception) {}
            try { block() } catch (_: Exception) {}
        }
        pendingLocalClear = job
        return job
    }
    fun currentClearGeneration(): Long = clearGeneration.get()
    // M4: cached owner id for cursor keys. Populated by restoreSession /
    // setCurrentUser, cleared on logout; cursorKey() falls back to a secure
    // read only while this is uninitialized (cold start before restore).
    @Volatile private var cachedOwnerId: String? = null
    val scope: CoroutineScope get() = appScope
    // Access-token expiry from the (unverified) payload — enough for the
    // restore decision; the server remains the authority on validity.
    private fun jwtExpired(token: String): Boolean {
        return try {
            val parts = token.split(".")
            // M-01: malformed tokens and missing/zero exp count as expired
            // for the restore decision (a refresh token can still renew).
            if (parts.size != 3) return true
            val payload = android.util.Base64.decode(
                parts[1],
                android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP
            )
            val exp = org.json.JSONObject(String(payload, Charsets.UTF_8)).optLong("exp", 0L)
            exp <= 0L || exp < (System.currentTimeMillis() / 1000L)
        } catch (_: Exception) { true }
    }
    // Blocking secure-storage reads: callers must invoke off the main thread
    // (ShopRepository launches this on Dispatchers.IO).
    fun restoreSession() {
        val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN, null)
        val loggedInUserId = secureStorage.getString(SecureStorage.KEY_USER_ID, null)
        val loggedInEmail = secureStorage.getString(StorageKeys.LOGGED_IN_EMAIL, null)
        val loggedInName = secureStorage.getString(StorageKeys.LOGGED_IN_NAME, null)
        val canonicalId = loggedInUserId?.takeIf { it.isNotBlank() }
        // A server response with an empty `name` used to make the next cold
        // start fall through to Login even though a valid token and userId
        // were still stored. Token + userId are the session contract; the
        // display name is cosmetic and falls back to email, then to the id.
        // An expired access token is only restorable when a refresh token
        // exists to renew it; expired-without-refresh drops the dead
        // credentials instead of resurrecting a zombie session every launch
        // (home screen with every API 401ing and the WS reconnect-looping).
        val accessExpired = !token.isNullOrBlank() && jwtExpired(token)
        val hasRefresh = !secureStorage.getString(SecureStorage.KEY_REFRESH_TOKEN, null).isNullOrBlank()
        if (!token.isNullOrBlank() && !canonicalId.isNullOrBlank() && (!accessExpired || hasRefresh)) {
            val phone = secureStorage.getString(StorageKeys.LOGGED_IN_PHONE, "") ?: ""
            val avatar = secureStorage.getString(StorageKeys.LOGGED_IN_AVATAR, "") ?: ""
            val cover = secureStorage.getString(StorageKeys.LOGGED_IN_COVER, "") ?: ""
            val respTime = secureStorage.getString(StorageKeys.LOGGED_IN_RESPONSE_TIME, "") ?: ""
            val payInfo = secureStorage.getString(StorageKeys.LOGGED_IN_PAYMENT_INFO, "") ?: ""
            val displayName = loggedInName?.takeIf { it.isNotBlank() }
                ?: loggedInEmail?.takeIf { it.isNotBlank() }
                ?: canonicalId
            // G-14: owner cache and currentUser move together under one lock;
            // a racing login for another account must not leave a stale owner.
            synchronized(ownerLock) {
                if (_currentUser.value == null || _currentUser.value?.id == canonicalId) {
                    cachedOwnerId = canonicalId
                }
            }
            if (cachedOwnerId == canonicalId) {
                try { ordersRepository.bindOwner(canonicalId) } catch (_: Exception) {}
            }
            // Never overwrite a user a racing login already restored.
            if (_currentUser.value == null) _currentUser.value = MerchantEntity(
                id = canonicalId,
                name = displayName,
                phone = phone,
                email = loggedInEmail ?: "",
                avatarUri = avatar,
                coverUri = cover,
                storeResponseTime = respTime,
                storePaymentInfo = payInfo,
                followersCount = 0,
                productsCount = 0,
                reelsCount = 0
            )
            scope.launch(Dispatchers.IO) {
                // A Room failure during session restore must not escape into the
                // application scope (it used to crash the process). The offline
                // merchant created above stays valid until the DB row is read.
                runCatching { shopDao.getMerchantById(canonicalId) }
                    .getOrNull()
                    ?.let { if (_currentUser.value?.id == canonicalId) _currentUser.value = it }
            }
            try { com.example.data.sync.SyncBroadcastReceiver.registerNetworkCallback(context.applicationContext) } catch (_: Exception) {}
            _sessionResolved.value = true
        } else {
            // A login may have completed while the keys above were being read
            // sequentially (slow keystore init). Re-read the token immediately
            // before clearing anything: if it no longer matches the snapshot,
            // a fresh login owns the session now — leave it untouched.
            val nowToken = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN, null)
            if (nowToken != token) {
                // M-01: a writer owns the session now; if it already published
                // a user, resolving here just avoids a stuck start gate.
                if (_currentUser.value != null) _sessionResolved.value = true
                return
            }
            _currentUser.value = null
            if (accessExpired && !hasRefresh) {
                secureStorage.remove(SecureStorage.KEY_AUTH_TOKEN)
                secureStorage.remove(SecureStorage.KEY_REFRESH_TOKEN)
            }
            if (!token.isNullOrBlank() && canonicalId.isNullOrBlank()) {
                secureStorage.remove(SecureStorage.KEY_AUTH_TOKEN)
                secureStorage.remove(SecureStorage.KEY_REFRESH_TOKEN)
            }
            if (token.isNullOrBlank() || canonicalId.isNullOrBlank() || (accessExpired && !hasRefresh)) {
                secureStorage.remove(StorageKeys.LOGGED_IN_EMAIL)
                secureStorage.remove(StorageKeys.LOGGED_IN_NAME)
                secureStorage.remove(StorageKeys.LOGGED_IN_PHONE)
                secureStorage.remove(StorageKeys.LOGGED_IN_AVATAR)
                secureStorage.remove(StorageKeys.LOGGED_IN_COVER)
                secureStorage.remove(SecureStorage.KEY_USER_ID)
            }
            _sessionResolved.value = true
        }
    }
    fun currentUserValue(): MerchantEntity? = _currentUser.value
    fun setCurrentUser(merchant: MerchantEntity?) {
        _currentUser.value = merchant
        _sessionResolved.value = true
        synchronized(ownerLock) {
            cachedOwnerId = merchant?.id?.takeIf { it.isNotBlank() }
        }
        // Orders owner comes from this volatile cache (no secure read on the
        // caller's thread); the heavy load happens on IO inside OrdersRepository.
        try { ordersRepository.bindOwner(merchant?.id) } catch (_: Exception) {}
    }
    /** Volatile owner for repositories that must not read secure storage inline. */
    fun cachedOwnerIdValue(): String? = cachedOwnerId?.takeIf { it.isNotBlank() }
    suspend fun awaitPendingLocalClear() {
        pendingLocalClear?.join()
    }
    fun updateCurrentUser(transform: (MerchantEntity?) -> MerchantEntity?) {
        _currentUser.value = transform(_currentUser.value)
    }
    private fun prefs(): SharedPreferences =
        context.getSharedPreferences("ghassanstore_cursor", Context.MODE_PRIVATE)
    // M4: cached owner first (populated by restoreSession/setCurrentUser);
    // secure read only as cold-start fallback. Avoids an encrypted-prefs
    // read on every hasCursorState/getStoredCursor/storeCursor call.
    private fun cursorOwner(): String =
        cachedOwnerId?.takeIf { it.isNotBlank() }
            ?: secureStorage.getString(SecureStorage.KEY_USER_ID, null)?.takeIf { it.isNotBlank() }
            ?: "anonymous"
    private fun cursorKey(feed: String): String {
        val owner = cursorOwner()
        return "cursor_${owner}_${feed}"
    }
    private fun cursorStateKey(feed: String): String {
        val owner = cursorOwner()
        return "cursor_state_${owner}_${feed}"
    }
    fun hasCursorState(feed: String): Boolean = try {
        val store = prefs()
        // Older app versions persisted only the cursor key, so treat that as initialized.
        store.getBoolean(cursorStateKey(feed), false) || store.contains(cursorKey(feed))
    } catch (_: Exception) { false }
    fun getStoredCursor(feed: String): String? =
        try { prefs().getString(cursorKey(feed), null)?.takeIf { it.isNotBlank() } } catch (_: Exception) { null }
    fun storeCursor(feed: String, cursor: String?) {
        try {
            val key = cursorKey(feed)
            prefs().edit().apply {
                // A stored-but-null cursor means the feed has been fully paginated.
                // This distinguishes "no first sync yet" from "reached the end".
                putBoolean(cursorStateKey(feed), true)
                if (cursor.isNullOrBlank()) remove(key) else putString(key, cursor)
            }.apply()
        } catch (_: Exception) {}
    }
    /**
     * @param capturedOwner outgoing account id captured by the caller on IO
     * (AuthStore.logout) — this function must stay free of secure-storage
     * reads because logout is invoked from the main thread (M-02).
     */
    fun clearSessionLocal(capturedOwner: String? = null) {
        clearGeneration.incrementAndGet()
        // Immediate in-memory teardown (credentials must stop being usable
        // the moment logout returns); every blocking store below moves to
        // the chained IO job, which applySession awaits before writing a new
        // session (awaitPendingLocalClear), preserving key ordering.
        val outgoingOwner = _currentUser.value?.id?.takeIf { it.isNotBlank() }
            ?: capturedOwner?.takeIf { it.isNotBlank() }
        com.example.core.di.RefreshFailFast.reset()
        com.example.core.security.TokenStore.clearToken()
        synchronized(ownerLock) { cachedOwnerId = null }
        _currentUser.value = null
        // Orders are stored under the current account's ownerKey. Do not erase
        // that durable offline queue on logout: bindOwner(null) clears the
        // in-memory view, and the next account loads only its own key.
        try { ordersRepository.bindOwner(null) } catch (_: Exception) {}
        try { com.example.data.calls.CallSignaling.stop() } catch (_: Exception) {}
        try { com.example.data.sync.SyncBroadcastReceiver.unregisterNetworkCallback(context) } catch (_: Exception) {}
        try { chatWsClient?.disconnect() } catch (_: Exception) {}
        try { chatWsClient?.clearSubscriptions() } catch (_: Exception) {}
        enqueueClear {
            // G-13: preserve EVERY account's unsynced work (owner-tagged
            // pending rows flush on that owner's next login); delete only
            // synced caches. Ownerless session caches (chat_history,
            // local_notifications) have no owner column and are
            // fully cleared. Unknown owner -> old full wipe.
            try {
                val owner = outgoingOwner?.takeIf { it.isNotBlank() }
                if (owner == null) {
                    shopDao.clearAllData()
                } else {
                    shopDao.deleteConversationsKeepPending(owner)
                    shopDao.deleteOrphanSentMessages()
                    shopDao.deleteSyncedProductsKeepAllPending()
                    shopDao.deleteSyncedReelsKeepAllPending()
                    shopDao.deleteFinishedReelOutbox()
                    shopDao.deleteMerchantsKeepPendingOwners(owner)
                    shopDao.deleteCredentialsNotOfOwner(owner)
                    shopDao.deleteOldComments(System.currentTimeMillis() - 24L * 60L * 60L * 1000L)
                    shopDao.deleteFollowersNotOfOwner(owner)
                    shopDao.deletePendingDeletesNotOfOwner(owner)
                    shopDao.clearChatHistory()
                    shopDao.clearNotifications()
                }
            } catch (_: Exception) {}
            try { draftRepository.clear() } catch (_: Exception) {}
            try { engagementRepository.clearForLogout() } catch (_: Exception) {}
            try {
                val wm = androidx.work.WorkManager.getInstance(context)
                wm.cancelAllWorkByTag("periodic_sync")
                wm.cancelAllWorkByTag("manual_sync")
                wm.cancelAllWorkByTag("sync_on_boot")
                wm.cancelAllWorkByTag("sync_on_connectivity")
                wm.cancelUniqueWork(com.example.data.sync.SyncManager.UNIQUE_SYNC_FLUSH)
                wm.cancelAllWorkByTag(com.example.data.sync.SyncManager.TAG_REEL_UPLOAD)
            } catch (_: Exception) {}
            try { com.google.firebase.messaging.FirebaseMessaging.getInstance().deleteToken() } catch (_: Exception) {}
            // F-20: consume the single authoritative session-key list (also
            // used by SecureStorage.clearSession) instead of a divergent copy.
            // Diff vs the old hard-coded list: SESSION_KEYS adds USER_EMAIL
            // and ACTIVE_FCM_TOKEN; the old list's only extra was the literal
            // "active_conversation_id" removed just below.
            for (key in StorageKeys.SESSION_KEYS) {
                try { secureStorage.remove(key) } catch (_: Exception) {}
            }
            // Device-level settings (theme/lang) are not session keys and
            // deliberately survive logout for the next account.
            try { context.getSharedPreferences("ghassanstore_cursor", android.content.Context.MODE_PRIVATE).edit().clear().apply() } catch (_: Exception) {}
            try { secureStorage.remove("active_conversation_id") } catch (_: Exception) {}
            try { context.getSharedPreferences("ghassanstore_views", android.content.Context.MODE_PRIVATE).edit().clear().apply() } catch (_: Exception) {}
            try { com.google.firebase.auth.FirebaseAuth.getInstance().signOut() } catch (_: Exception) {}
        }
    }
    suspend fun wipeLocalData() {
        // Account deletion path: unlike logout, EVERYTHING goes — including
        // the outgoing owner's pending rows preserved by clearSessionLocal.
        // G-01: chained onto the same pipeline (never a parallel job), so
        // awaitPendingLocalClear() truly waits for both phases.
        clearSessionLocal()
        enqueueClear { shopDao.clearAllData() }
    }
}
