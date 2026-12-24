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
    private val _sessionResolved = MutableStateFlow(false)
    val sessionResolved: StateFlow<Boolean> = _sessionResolved.asStateFlow()
    @Volatile private var pendingLocalClear: Job? = null
    private val clearGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val ownerLock = Any()
    private val clearQueueLock = Any()
    private fun enqueueClear(block: suspend () -> Unit): Job = synchronized(clearQueueLock) {
        val previous = pendingLocalClear
        val job = scope.launch(Dispatchers.IO) {
            try { previous?.join() } catch (_: Exception) {}
            try { block() } catch (_: Exception) {}
        }
        pendingLocalClear = job
        job
    }
    fun currentClearGeneration(): Long = clearGeneration.get()
    @Volatile private var cachedOwnerId: String? = null
    val scope: CoroutineScope get() = appScope
    private fun jwtExpired(token: String): Boolean {
        return try {
            val parts = token.split(".")
            if (parts.size != 3) return true
            val payload = android.util.Base64.decode(
                parts[1],
                android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP
            )
            val exp = org.json.JSONObject(String(payload, Charsets.UTF_8)).optLong("exp", 0L)
            exp <= 0L || exp < (System.currentTimeMillis() / 1000L)
        } catch (_: Exception) { true }
    }
    fun restoreSession() {
        val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN, null)
        val loggedInUserId = secureStorage.getString(SecureStorage.KEY_USER_ID, null)
        val loggedInEmail = secureStorage.getString(StorageKeys.LOGGED_IN_EMAIL, null)
        val loggedInName = secureStorage.getString(StorageKeys.LOGGED_IN_NAME, null)
        val canonicalId = loggedInUserId?.takeIf { it.isNotBlank() }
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
            synchronized(ownerLock) {
                if (_currentUser.value == null || _currentUser.value?.id == canonicalId) {
                    cachedOwnerId = canonicalId
                }
            }
            if (cachedOwnerId == canonicalId) {
                try { ordersRepository.bindOwner(canonicalId) } catch (_: Exception) {}
            }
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
                runCatching { shopDao.getMerchantById(canonicalId) }
                    .getOrNull()
                    ?.let { if (_currentUser.value?.id == canonicalId) _currentUser.value = it }
            }
            try { com.example.data.sync.SyncBroadcastReceiver.registerNetworkCallback(context.applicationContext) } catch (_: Exception) {}
            _sessionResolved.value = true
        } else {
            val nowToken = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN, null)
            if (nowToken != token) {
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
                secureStorage.remove(StorageKeys.LOGGED_IN_RESPONSE_TIME)
                secureStorage.remove(StorageKeys.LOGGED_IN_PAYMENT_INFO)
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
        try { ordersRepository.bindOwner(merchant?.id) } catch (_: Exception) {}
    }
    fun cachedOwnerIdValue(): String? = cachedOwnerId?.takeIf { it.isNotBlank() }
    suspend fun awaitPendingLocalClear() {
        pendingLocalClear?.join()
    }
    fun updateCurrentUser(transform: (MerchantEntity?) -> MerchantEntity?) {
        val updated = transform(_currentUser.value)
        _currentUser.value = updated
        // Keep owner-derived state in sync like setCurrentUser does; otherwise
        // cachedOwnerId/orders owner go stale if the transform changes the id.
        synchronized(ownerLock) {
            cachedOwnerId = updated?.id?.takeIf { it.isNotBlank() }
        }
        try { ordersRepository.bindOwner(updated?.id) } catch (_: Exception) {}
    }
    private fun prefs(): SharedPreferences =
        context.getSharedPreferences("ghassanstore_cursor", Context.MODE_PRIVATE)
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
        store.getBoolean(cursorStateKey(feed), false) || store.contains(cursorKey(feed))
    } catch (_: Exception) { false }
    fun getStoredCursor(feed: String): String? =
        try { prefs().getString(cursorKey(feed), null)?.takeIf { it.isNotBlank() } } catch (_: Exception) { null }
    fun storeCursor(feed: String, cursor: String?) {
        try {
            val key = cursorKey(feed)
            prefs().edit().apply {
                putBoolean(cursorStateKey(feed), true)
                if (cursor.isNullOrBlank()) remove(key) else putString(key, cursor)
            }.apply()
        } catch (_: Exception) {}
    }
    fun clearSessionLocal(capturedOwner: String? = null) {
        clearGeneration.incrementAndGet()
        val outgoingOwner = _currentUser.value?.id?.takeIf { it.isNotBlank() }
            ?: capturedOwner?.takeIf { it.isNotBlank() }
        com.example.core.di.RefreshFailFast.reset()
        com.example.core.security.TokenStore.clearToken()
        synchronized(ownerLock) { cachedOwnerId = null }
        _currentUser.value = null
        try { ordersRepository.bindOwner(null) } catch (_: Exception) {}
        try { com.example.data.sync.SyncBroadcastReceiver.unregisterNetworkCallback(context) } catch (_: Exception) {}
        try { chatWsClient?.disconnect() } catch (_: Exception) {}
        try { chatWsClient?.clearSubscriptions() } catch (_: Exception) {}
        enqueueClear {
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
            for (key in StorageKeys.SESSION_KEYS) {
                try { secureStorage.remove(key) } catch (_: Exception) {}
            }
            try { context.getSharedPreferences("ghassanstore_cursor", android.content.Context.MODE_PRIVATE).edit().clear().apply() } catch (_: Exception) {}
            try { secureStorage.remove("active_conversation_id") } catch (_: Exception) {}
            try { context.getSharedPreferences("ghassanstore_views", android.content.Context.MODE_PRIVATE).edit().clear().apply() } catch (_: Exception) {}
            try { com.google.firebase.auth.FirebaseAuth.getInstance().signOut() } catch (_: Exception) {}
        }
    }
    suspend fun wipeLocalData() {
        clearSessionLocal()
        enqueueClear { shopDao.clearAllData() }
    }
}
