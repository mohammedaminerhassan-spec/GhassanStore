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
    private val shopRepository: ShopRepository
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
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

    private suspend fun syncProducts() {
        // shopRepository now returns false on transport failure (previously it
        // swallowed everything, so retry was dead). Throw to trigger retry.
        val ok = try {
            shopRepository.syncProductsFromServer()
        } catch (e: Exception) {
            Timber.e(e, "syncProducts failed")
            throw e
        }
        if (!ok) throw java.io.IOException("products sync transport failure")
        Timber.i("SyncWorker: products synced via repository")
    }

    private suspend fun syncReels() {
        val ok = try {
            shopRepository.syncReelsFromServer()
        } catch (e: Exception) {
            Timber.e(e, "syncReels failed")
            throw e
        }
        if (!ok) throw java.io.IOException("reels sync transport failure")
        Timber.i("SyncWorker: reels synced via repository")
    }
}
