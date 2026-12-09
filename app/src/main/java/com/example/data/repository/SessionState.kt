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
    private val likedReels = MutableStateFlow<Set<String>>(emptySet())
    private val reelReactions = MutableStateFlow<Map<String, String>>(emptyMap())
    @Volatile private var pendingLocalClear: Job? = null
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
            val displayName = loggedInName?.takeIf { it.isNotBlank() }
                ?: loggedInEmail?.takeIf { it.isNotBlank() }
                ?: canonicalId
            // Never overwrite a user a racing login already restored.
            if (_currentUser.value == null) _currentUser.value = MerchantEntity(
                id = canonicalId,
                name = displayName,
                phone = phone,
                email = loggedInEmail ?: "",
                avatarUri = avatar,
                coverUri = cover,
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
        }
    }
    fun currentUserValue(): MerchantEntity? = _currentUser.value
    fun setCurrentUser(merchant: MerchantEntity?) {
        _currentUser.value = merchant
        try { ordersRepository.switchAccount(merchant?.id) } catch (_: Exception) {}
    }
    suspend fun awaitPendingLocalClear() {
        pendingLocalClear?.join()
    }
    fun updateCurrentUser(transform: (MerchantEntity?) -> MerchantEntity?) {
        _currentUser.value = transform(_currentUser.value)
    }
    fun applyLikeLocal(reelId: String, likedNow: Boolean?): Boolean {
        // Compare-and-set loop instead of read-modify-write: concurrent toggles
        // from the UI and the application scope used to drop updates.
        while (true) {
            val current = likedReels.value
            val next = current.toMutableSet()
            val liked: Boolean = if (likedNow != null) {
                if (likedNow) next.add(reelId) else next.remove(reelId)
                likedNow
            } else {
                if (next.contains(reelId)) {
                    next.remove(reelId)
                    false
                } else {
                    next.add(reelId)
                    true
                }
            }
            if (likedReels.compareAndSet(current, next)) return liked
        }
    }
    fun isReelLiked(reelId: String): Boolean = likedReels.value.contains(reelId)
    fun likedReelIds(): Flow<Set<String>> = likedReels.asStateFlow()
    fun reelReactions(): Flow<Map<String, String>> = reelReactions.asStateFlow()
    fun setReelReaction(reelId: String, reaction: String?) {
        val current = reelReactions.value.toMutableMap()
        if (reaction == null) {
            current.remove(reelId)
        } else {
            current[reelId] = reaction
        }
        reelReactions.value = current
    }
    fun getReelReaction(reelId: String): String? = reelReactions.value[reelId]
    private fun prefs(): SharedPreferences =
        context.getSharedPreferences("ghassanstore_cursor", Context.MODE_PRIVATE)
    private fun cursorKey(feed: String): String {
        val owner = secureStorage.getString(SecureStorage.KEY_USER_ID, null)?.takeIf { it.isNotBlank() } ?: "anonymous"
        return "cursor_${owner}_${feed}"
    }
    private fun cursorStateKey(feed: String): String {
        val owner = secureStorage.getString(SecureStorage.KEY_USER_ID, null)?.takeIf { it.isNotBlank() } ?: "anonymous"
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
        pendingLocalClear = scope.launch(Dispatchers.IO) { try { shopDao.clearAllData() } catch (_: Exception) {} }
        try { draftRepository.clear() } catch (_: Exception) {}
        try { engagementRepository.clearForLogout() } catch (_: Exception) {}
        // Orders are stored under the current account's ownerKey. Do not erase
        // that durable offline queue on logout: switchAccount(null) below clears
        // the in-memory view, and the next account loads only its own key. This
        // preserves pending offline orders without exposing them to another user.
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
        com.example.core.di.RefreshFailFast.reset()
        com.example.data.ai.remote.TokenStore.clearToken()
        com.example.data.calls.CallSignaling.stop()
        try { com.example.data.sync.SyncBroadcastReceiver.unregisterNetworkCallback(context) } catch (_: Exception) {}
        try { chatWsClient?.disconnect() } catch (_: Exception) {}
        try { context.getSharedPreferences("ghassanstore_cursor", android.content.Context.MODE_PRIVATE).edit().clear().apply() } catch (_: Exception) {}
        try { secureStorage.remove("active_conversation_id") } catch (_: Exception) {}
        try { context.getSharedPreferences("ghassanstore_views", android.content.Context.MODE_PRIVATE).edit().clear().apply() } catch (_: Exception) {}
        try { com.google.firebase.auth.FirebaseAuth.getInstance().signOut() } catch (_: Exception) {}
        _currentUser.value = null
        try { ordersRepository.switchAccount(null) } catch (_: Exception) {}
        likedReels.value = emptySet()
        reelReactions.value = emptyMap()
    }
    suspend fun wipeLocalData() {
        clearSessionLocal()
    }
}
