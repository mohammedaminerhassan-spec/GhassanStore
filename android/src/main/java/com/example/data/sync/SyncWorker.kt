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
    private val authApiService: com.example.data.ai.remote.AuthApiService
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            // P0 FIX FCM retry: flush pending token when VALIDATED (connected).
            flushPendingPushToken()
            // P1: flush offline create-queues before pulling (products + reels PENDING).
            try { shopRepository.flushOfflineQueue() } catch (_: Exception) {}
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
            val prefs = applicationContext.getSharedPreferences("ghassanstore_fcm", Context.MODE_PRIVATE)
            val pending = prefs.getString(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN, null)
            if (pending.isNullOrBlank()) return
            val resp = try {
                authApiService.registerPush(
                    com.example.data.ai.remote.PushRegisterRequestDto(pending, "android")
                )
            } catch (_: Exception) { null }
            if (resp?.isSuccessful == true) {
                prefs.edit().remove(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN).apply()
            } else {
                // Fallback via CallRepository instance (uses same endpoint).
                try { com.example.data.calls.CallRepository.registerPushToken(pending) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    private suspend fun syncProducts() {
        // shopRepository now returns false on transport failure (previously it
        // swallowed everything, so retry was dead). Throw to trigger retry.
        // P1: background full sync uses deep cursor window (50 pages); UI uses 5.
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
