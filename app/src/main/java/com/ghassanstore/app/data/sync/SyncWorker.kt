package com.ghassanstore.app.data.sync
import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ghassanstore.app.data.repository.ShopRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import androidx.core.content.edit
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val shopRepository: ShopRepository,
    private val authApiService: com.ghassanstore.app.data.ai.remote.AuthApiService,
    private val secureStorage: com.ghassanstore.app.core.security.SecureStorage,
    private val shopDao: com.ghassanstore.app.data.database.ShopDao
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        var allOk = true
        if (isSignedIn()) {
            if (!runLeg("flushPendingPushToken") { flushPendingPushToken() }) allOk = false
        }
        val syncType = inputData.getString("sync_type") ?: "full"
        if (isSignedIn()) {
            if (!runLeg("flushOfflineQueue") { shopRepository.flushOfflineQueue() }) allOk = false
            if (!runLeg("flushPendingOrders") { shopRepository.flushPendingOrders() >= 0 }) allOk = false
            if (!runLeg("flushAllPendingMessages") { shopRepository.flushAllPendingMessages() >= 0 }) allOk = false
            if (!runLeg("flushPendingComments") { shopRepository.flushPendingComments() >= 0 }) allOk = false
            try {
                val currentUserId = secureStorage.getString(com.ghassanstore.app.core.security.SecureStorage.KEY_USER_ID, null)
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
        try { com.ghassanstore.app.data.media.MediaStorage.trimAgedCache(applicationContext) } catch (_: Exception) {}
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

    private suspend fun flushPendingPushToken(): Boolean {
        if (!isSignedIn()) return true
        try {
            val pending = try {
                secureStorage.getString(com.ghassanstore.app.core.security.StorageKeys.PENDING_FCM_TOKEN, null)
                    ?.takeIf { it.isNotBlank() }
                    ?: migrateLegacyFcmToken()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) { migrateLegacyFcmToken() }
            if (pending.isNullOrBlank()) return true
            val resp = try {
                authApiService.registerPush(
                    com.ghassanstore.app.data.ai.remote.PushRegisterRequestDto(pending, "android")
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) { null }
            if (resp?.isSuccessful == true) {
                try { secureStorage.remove(com.ghassanstore.app.core.security.StorageKeys.PENDING_FCM_TOKEN) } catch (_: Exception) {}
                return true
            }
            if (resp == null) {
                val fallbackOk = try {
                    com.ghassanstore.app.data.push.PushRegistrar.registerPushToken(pending)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) { false }
                if (fallbackOk) {
                    try { secureStorage.remove(com.ghassanstore.app.core.security.StorageKeys.PENDING_FCM_TOKEN) } catch (_: Exception) {}
                    return true
                }
            }
            return false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
    }
    private fun migrateLegacyFcmToken(): String? {
        return try {
            val prefs = applicationContext.getSharedPreferences("ghassanstore_fcm", Context.MODE_PRIVATE)
            val legacy = prefs.getString(com.ghassanstore.app.core.security.StorageKeys.PENDING_FCM_TOKEN, null)
            if (!legacy.isNullOrBlank()) {
                val putOk = runCatching {
                    secureStorage.putString(com.ghassanstore.app.core.security.StorageKeys.PENDING_FCM_TOKEN, legacy)
                }.isSuccess
                if (putOk) {
                    try { prefs.edit { remove(com.ghassanstore.app.core.security.StorageKeys.PENDING_FCM_TOKEN) } } catch (_: Exception) {}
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
        !com.ghassanstore.app.core.security.TokenStore.getToken().isNullOrBlank() ||
            !secureStorage.getString(com.ghassanstore.app.core.security.StorageKeys.AUTH_TOKEN, null).isNullOrBlank()
    } catch (_: Exception) {
        false
    }
    companion object {
        private const val TAG = "SyncWorker"
    }
}
