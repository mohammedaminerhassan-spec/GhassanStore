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
            if (parts.size != 3) return false
            val payload = android.util.Base64.decode(
                parts[1],
                android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP
            )
            val exp = org.json.JSONObject(String(payload, Charsets.UTF_8)).optLong("exp", 0L)
            exp in 1 until (System.currentTimeMillis() / 1000L)
        } catch (_: Exception) { false }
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
            cachedOwnerId = canonicalId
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
            if (nowToken != token) return
            _currentUser.value = null
            if (accessExpired && !hasRefresh) {
                secureStorage.remove(SecureStorage.KEY_AUTH_TOKEN)
                secureStorage.remove(SecureStorage.KEY_REFRESH_TOKEN)
            }
            if (!token.isNullOrBlank() && canonicalId.isNullOrBlank()) {
                secureStorage.remove(SecureStorage.KEY_AUTH_TOKEN)
                secureStorage.remove(SecureStorage.KEY_REFRESH_TOKEN)
            }
            if (token.isNullOrBlank() || canonicalId.isNullOrBlank()) {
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
        cachedOwnerId = merchant?.id?.takeIf { it.isNotBlank() }
        try { ordersRepository.switchAccount(merchant?.id) } catch (_: Exception) {}
    }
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
    fun clearSessionLocal() {
        // Immediate in-memory teardown (credentials must stop being usable
        // the moment logout returns); every blocking store below moves to
        // the IO job, which applySession awaits before writing a new
        // session (awaitPendingLocalClear), preserving key ordering.
        // H4: capture the outgoing owner BEFORE nulling, so the IO wipe can
        // preserve this account's unsynced local_ products + reel outbox
        // (they flush on its next login via SyncStore) instead of destroying
        // them. Fallback: persisted user id if memory was already cleared.
        val outgoingOwner = _currentUser.value?.id?.takeIf { it.isNotBlank() }
            ?: try { secureStorage.getString(SecureStorage.KEY_USER_ID, null) } catch (_: Exception) { null }
        com.example.core.di.RefreshFailFast.reset()
        com.example.data.ai.remote.TokenStore.clearToken()
        cachedOwnerId = null
        _currentUser.value = null
        // Orders are stored under the current account's ownerKey. Do not erase
        // that durable offline queue on logout: switchAccount(null) clears
        // the in-memory view, and the next account loads only its own key. This
        // preserves pending offline orders without exposing them to another user.
        try { ordersRepository.switchAccount(null) } catch (_: Exception) {}
        try { com.example.data.calls.CallSignaling.stop() } catch (_: Exception) {}
        try { com.example.data.sync.SyncBroadcastReceiver.unregisterNetworkCallback(context) } catch (_: Exception) {}
        try { chatWsClient?.disconnect() } catch (_: Exception) {}
        pendingLocalClear = scope.launch(Dispatchers.IO) {
            // H4: owner-scoped wipe. Deletes other accounts' rows; preserves
            // the outgoing owner's local_ products, reel_outbox (+reels),
            // own comments/conversations and merchant row so its unsynced
            // work flushes on next login. Ownerless session caches
            // (chat_history, local_notifications, ai_cache) have no owner
            // column and are fully cleared. Unknown owner -> old full wipe.
            try {
                val owner = outgoingOwner?.takeIf { it.isNotBlank() }
                if (owner == null) {
                    shopDao.clearAllData()
                } else {
                    shopDao.deleteMessagesNotOfOwner(owner)
                    shopDao.deleteConversationsNotOfOwner(owner)
                    shopDao.deleteProductsExceptOwnerPending(owner)
                    shopDao.deleteReelsExceptOwnerPending(owner)
                    shopDao.deleteReelOutboxNotOfOwner(owner)
                    shopDao.deleteMerchantsNotOfOwner(owner)
                    shopDao.deleteCredentialsNotOfOwner(owner)
                    shopDao.deleteCommentsNotOfOwner(owner)
                    shopDao.deleteFollowersNotOfOwner(owner)
                    shopDao.clearChatHistory()
                    shopDao.clearNotifications()
                    shopDao.clearAiCache()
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
                wm.cancelAllWorkByTag(com.example.data.sync.SyncManager.TAG_REEL_UPLOAD)
            } catch (_: Exception) {}
            try { com.google.firebase.messaging.FirebaseMessaging.getInstance().deleteToken() } catch (_: Exception) {}
            secureStorage.remove(StorageKeys.LOGGED_IN_EMAIL)
            secureStorage.remove(StorageKeys.LOGGED_IN_NAME)
            secureStorage.remove(StorageKeys.LOGGED_IN_PHONE)
            secureStorage.remove(StorageKeys.LOGGED_IN_AVATAR)
            secureStorage.remove(StorageKeys.LOGGED_IN_COVER)
            secureStorage.remove(StorageKeys.LOGGED_IN_RESPONSE_TIME)
            secureStorage.remove(StorageKeys.LOGGED_IN_PAYMENT_INFO)
            secureStorage.remove(SecureStorage.KEY_AUTH_TOKEN)
            secureStorage.remove(SecureStorage.KEY_REFRESH_TOKEN)
            secureStorage.remove(SecureStorage.KEY_USER_ID)
            secureStorage.remove(StorageKeys.IS_PREMIUM)
            secureStorage.remove(StorageKeys.SUBSCRIPTION_PLAN)
            secureStorage.remove(StorageKeys.PREMIUM_SINCE)
            secureStorage.remove(StorageKeys.PENDING_PAYPAL_ORDER_ID)
            secureStorage.remove(StorageKeys.PENDING_PAYPAL_PLAN_ID)
            secureStorage.remove(StorageKeys.PENDING_FCM_TOKEN)
            // BIOMETRIC_ENABLED, PIN_HASH and ENCRYPTION_KEY are device-level
            // security settings, not session credentials. They intentionally survive
            // logout so the next account can still unlock the app. An explicit
            // "reset security / forget this device" flow should clear them instead.
            try { context.getSharedPreferences("ghassanstore_cursor", android.content.Context.MODE_PRIVATE).edit().clear().apply() } catch (_: Exception) {}
            try { secureStorage.remove("active_conversation_id") } catch (_: Exception) {}
            try { context.getSharedPreferences("ghassanstore_views", android.content.Context.MODE_PRIVATE).edit().clear().apply() } catch (_: Exception) {}
            try { com.google.firebase.auth.FirebaseAuth.getInstance().signOut() } catch (_: Exception) {}
        }
    }
    suspend fun wipeLocalData() {
        // Account deletion path: unlike logout, EVERYTHING goes — including
        // the outgoing owner's pending rows preserved by clearSessionLocal.
        clearSessionLocal()
        pendingLocalClear = scope.launch(Dispatchers.IO) {
            try { shopDao.clearAllData() } catch (_: Exception) {}
        }
    }
}
