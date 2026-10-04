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

            try { shopRepository.flushOfflineQueue() } catch (_: Exception) {}
            try { aiCacheDao.pruneExpired() } catch (_: Exception) {}

            try { com.example.data.media.MediaStorage.trimAgedCache(applicationContext) } catch (_: Exception) {}
            val syncType = inputData.getString("sync_type") ?: "full"
            when (syncType) {
                "products" -> syncProducts()
                "reels" -> syncReels()
                else -> { syncProducts(); syncReels() }
            }
            Result.success()
        } catch (e: Exception) {
            Timber.e(e, "SyncWorker failed")
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    private suspend fun flushPendingPushToken() {
        try {

            val securePending = try {
                secureStorage.getString(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN, null)
            } catch (_: Exception) { null }
            val prefs = applicationContext.getSharedPreferences("ghassanstore_fcm", Context.MODE_PRIVATE)
            val pending = securePending?.takeIf { it.isNotBlank() }
                ?: prefs.getString(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN, null)
            if (pending.isNullOrBlank()) return
            val resp = try {
                authApiService.registerPush(
                    com.example.data.ai.remote.PushRegisterRequestDto(pending, "android")
                )
            } catch (_: Exception) { null }
            if (resp?.isSuccessful == true) {
                try { secureStorage.remove(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN) } catch (_: Exception) {}
                prefs.edit().remove(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN).apply()
            } else {

                try { com.example.data.calls.CallRepository.registerPushToken(pending) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    private suspend fun syncProducts() {

        val ok = try {
            shopRepository.syncProductsFromServer(maxPages = 50)
        } catch (e: Exception) {
            Timber.e(e, "syncProducts failed")
            throw e
        }
        if (!ok) throw java.io.IOException("products sync transport failure")
        Timber.i("SyncWorker: products synced via repository")
    }

    private suspend fun syncReels() {
        val ok = try {
            shopRepository.syncReelsFromServer(maxPages = 50)
        } catch (e: Exception) {
            Timber.e(e, "syncReels failed")
            throw e
        }
        if (!ok) throw java.io.IOException("reels sync transport failure")
        Timber.i("SyncWorker: reels synced via repository")
    }
}
