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
    // P2 FIX: تقليم AI cache المنتهي دورياً — pruneExpired كانت معرفة بلا منادٍ
    // (تراكم صفوف منتهية بلا حد). AiCacheDao مربوط في Hilt (RepositoryModule).
    private val aiCacheDao: com.example.data.ai.local.AiCacheDao,
    // P3 FIX: قراءة التوكن المعلق من المخزن المشفر أولاً (انظر FCM service).
    private val secureStorage: com.example.core.security.SecureStorage
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            // P0 FIX FCM retry: flush pending token when VALIDATED (connected).
            flushPendingPushToken()
            // P1: flush offline create-queues before pulling (products + reels PENDING).
            try { shopRepository.flushOfflineQueue() } catch (_: Exception) {}
            try { aiCacheDao.pruneExpired() } catch (_: Exception) {}
            // P4 FIX: تقليم الكاش العابر (temp/thumbnails > 3 أيام) كل مزامنة.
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
            // P3 FIX: المخزن المشفر أولاً، prefs العادية fallback (توكن قديمة
            // كُتبت قبل الترحيل). عند النجاح نمسح من الاثنين.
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
