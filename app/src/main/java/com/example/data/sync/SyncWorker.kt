package com.example.data.sync
import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.repository.ShopRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import timber.log.Timber
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val shopRepository: ShopRepository,
    private val authApiService: com.example.data.ai.remote.AuthApiService,
    private val aiCacheDao: com.example.data.ai.local.AiCacheDao,
    private val secureStorage: com.example.core.security.SecureStorage
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        return try {
            flushPendingPushToken()
            var queueFlushed = true
            try {
                queueFlushed = shopRepository.flushOfflineQueue()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "flushOfflineQueue failed")
                queueFlushed = false
            }
            try { aiCacheDao.pruneExpired() } catch (_: Exception) {}
            try { com.example.data.media.MediaStorage.trimAgedCache(applicationContext) } catch (_: Exception) {}
            val currentUserId = secureStorage.getString(com.example.core.security.SecureStorage.KEY_USER_ID, null)
            if (!currentUserId.isNullOrBlank()) {
                try {
                    shopRepository.resumePendingReelUploads(currentUserId)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "resumePendingReelUploads failed")
                }
            }
            val syncType = inputData.getString("sync_type") ?: "full"
            when (syncType) {
                "products" -> syncProducts()
                "reels" -> syncReels()
                else -> { syncProducts(); syncReels() }
            }
            if (!queueFlushed) {
                Timber.w("SyncWorker: offline queue flush reported failure, retrying")
                if (runAttemptCount < 3) return Result.retry() else return Result.failure()
            }
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "SyncWorker failed")
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
    private suspend fun flushPendingPushToken() {
        try {
            val pending = try {
                secureStorage.getString(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN, null)
                    ?.takeIf { it.isNotBlank() }
                    ?: migrateLegacyFcmToken()
            } catch (_: Exception) { migrateLegacyFcmToken() }
            if (pending.isNullOrBlank()) return
            val resp = try {
                authApiService.registerPush(
                    com.example.data.ai.remote.PushRegisterRequestDto(pending, "android")
                )
            } catch (_: Exception) { null }
            if (resp?.isSuccessful == true) {
                try { secureStorage.remove(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN) } catch (_: Exception) {}
            } else {
                // Fallback succeeded? Clear the pending flag too (was: only
                // the first attempt cleared it, so the same token
                // re-registered every 15 minutes for the life of the install).
                val fallbackOk = try {
                    com.example.data.calls.CallRepository.registerPushToken(pending)
                } catch (_: Exception) { false }
                if (fallbackOk) {
                    try { secureStorage.remove(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN) } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
    }
    private fun migrateLegacyFcmToken(): String? {
        return try {
            val prefs = applicationContext.getSharedPreferences("ghassanstore_fcm", Context.MODE_PRIVATE)
            val legacy = prefs.getString(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN, null)
            if (!legacy.isNullOrBlank()) {
                try { secureStorage.putString(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN, legacy) } catch (_: Exception) {}
                try { prefs.edit().remove(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN).apply() } catch (_: Exception) {}
            }
            legacy?.takeIf { it.isNotBlank() }
        } catch (_: Exception) { null }
    }
    private suspend fun syncProducts() {
        // The catalogue is only pulled when there is a session. Before the
        // user signs in the app must not ask the server for products, and
        // the feed is paginated: ONE page per sync, the next page is
        // requested by the UI when the user scrolls to the end of the list.
        if (!isSignedIn()) return
        val ok = try {
            shopRepository.syncProductsFromServer(maxPages = 1, preserveCursor = true)
        } catch (e: Exception) {
            Timber.e(e, "syncProducts failed")
            throw e
        }
        if (!ok) throw java.io.IOException("products sync transport failure")
        Timber.i("SyncWorker: products page synced via repository")
    }
    private suspend fun syncReels() {
        if (!isSignedIn()) return
        val ok = try {
            shopRepository.syncReelsFromServer(maxPages = 1, preserveCursor = true)
        } catch (e: Exception) {
            Timber.e(e, "syncReels failed")
            throw e
        }
        if (!ok) throw java.io.IOException("reels sync transport failure")
        Timber.i("SyncWorker: reels page synced via repository")
    }
    private suspend fun isSignedIn(): Boolean = try {
        !secureStorage.getString(com.example.core.security.StorageKeys.AUTH_TOKEN, null).isNullOrBlank()
    } catch (_: Exception) {
        false
    }
}
