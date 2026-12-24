package com.example.data.sync
import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.repository.ShopRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val shopRepository: ShopRepository,
    private val authApiService: com.example.data.ai.remote.AuthApiService,
    private val secureStorage: com.example.core.security.SecureStorage,
    private val shopDao: com.example.data.database.ShopDao
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        var allOk = true
        if (isSignedIn()) {
            if (!runLeg("flushPendingPushToken") { flushPendingPushToken(); true }) allOk = false
        }
        val syncType = inputData.getString("sync_type") ?: "full"
        if (isSignedIn()) {
            if (!runLeg("flushOfflineQueue") { shopRepository.flushOfflineQueue() }) allOk = false
            if (!runLeg("flushPendingOrders") { shopRepository.flushPendingOrders() >= 0 }) allOk = false
            if (!runLeg("flushAllPendingMessages") { shopRepository.flushAllPendingMessages() >= 0 }) allOk = false
            if (!runLeg("flushPendingComments") { shopRepository.flushPendingComments() >= 0 }) allOk = false
            try {
                val currentUserId = secureStorage.getString(com.example.core.security.SecureStorage.KEY_USER_ID, null)
                if (!currentUserId.isNullOrBlank()) {
                    runLeg("resumePendingReelUploads") { shopRepository.resumePendingReelUploads(currentUserId); true }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "resumePendingReelUploads failed", e)
            }
            when (syncType) {
                "products" -> if (!runLeg("syncProducts") { syncProducts() }) allOk = false
                "reels" -> if (!runLeg("syncReels") { syncReels() }) allOk = false
                else -> {
                    if (!runLeg("syncProducts") { syncProducts() }) allOk = false
                    if (!runLeg("syncReels") { syncReels() }) allOk = false
                }
            }
        }
        try { com.example.data.media.MediaStorage.trimAgedCache(applicationContext) } catch (_: Exception) {}
        try { shopDao.trimAllCaches() } catch (_: Exception) {}
        return if (allOk) {
            Result.success()
        } else if (runAttemptCount < 3) {
            Result.retry()
        } else {
            Result.failure()
        }
    }

    private suspend fun runLeg(name: String, block: suspend () -> Boolean): Boolean {
        return try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "$name failed", e)
            false
        }
    }

    private suspend fun flushPendingPushToken() {
        if (!isSignedIn()) return
        try {
            val pending = try {
                secureStorage.getString(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN, null)
                    ?.takeIf { it.isNotBlank() }
                    ?: migrateLegacyFcmToken()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) { migrateLegacyFcmToken() }
            if (pending.isNullOrBlank()) return
            val resp = try {
                authApiService.registerPush(
                    com.example.data.ai.remote.PushRegisterRequestDto(pending, "android")
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) { null }
            if (resp?.isSuccessful == true) {
                try { secureStorage.remove(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN) } catch (_: Exception) {}
                return
            }
            if (resp == null) {
                val fallbackOk = try {
                    com.example.data.push.PushRegistrar.registerPushToken(pending)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) { false }
                if (fallbackOk) {
                    try { secureStorage.remove(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN) } catch (_: Exception) {}
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {}
    }
    private fun migrateLegacyFcmToken(): String? {
        return try {
            val prefs = applicationContext.getSharedPreferences("ghassanstore_fcm", Context.MODE_PRIVATE)
            val legacy = prefs.getString(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN, null)
            if (!legacy.isNullOrBlank()) {
                // Only drop the legacy plaintext copy once it is safely persisted;
                // otherwise a failed secure write would permanently lose the token.
                val putOk = runCatching {
                    secureStorage.putString(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN, legacy)
                }.isSuccess
                if (putOk) {
                    try { prefs.edit().remove(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN).apply() } catch (_: Exception) {}
                }
            }
            legacy?.takeIf { it.isNotBlank() }
        } catch (_: Exception) { null }
    }
    private suspend fun syncProducts(): Boolean {
        if (!isSignedIn()) return true
        val ok = shopRepository.syncProductsFromServer(maxPages = 1, preserveCursor = true)
        if (!ok) {
            Log.w(TAG, "products page sync reported failure")
            return false
        }
        return true
    }
    private suspend fun syncReels(): Boolean {
        if (!isSignedIn()) return true
        val ok = shopRepository.syncReelsFromServer(maxPages = 1, preserveCursor = true)
        if (!ok) {
            Log.w(TAG, "reels page sync reported failure")
            return false
        }
        return true
    }
    private suspend fun isSignedIn(): Boolean = try {
        !com.example.core.security.TokenStore.getToken().isNullOrBlank() ||
            !secureStorage.getString(com.example.core.security.StorageKeys.AUTH_TOKEN, null).isNullOrBlank()
    } catch (_: Exception) {
        false
    }
    companion object {
        private const val TAG = "SyncWorker"
    }
}
