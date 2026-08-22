package com.example.data.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.ai.remote.AiApiClient
import com.example.data.database.ShopDatabase
import timber.log.Timber

class SyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val db = ShopDatabase.getDatabase(appContext)
    private val shopDao = db.shopDao()

    override suspend fun doWork(): Result {
        return try {
            val syncType = inputData.getString("sync_type") ?: "full"
            when (syncType) {
                "products" -> syncProducts()
                "reels" -> syncReels()
                else -> { syncProducts(); syncReels(); syncMerchants() }
            }
            Result.success()
        } catch (e: Exception) {
            Timber.e(e, "SyncWorker failed")
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    private suspend fun syncProducts() {
        val response = AiApiClient.service.getProducts(page = 1, limit = 200)
        if (response.isSuccessful) {
            val serverProducts = response.body()?.products ?: emptyList()
            // Guard: never overwrite richer local rows (images, phone, location…).
            // Only insert products that don't exist locally yet.
            val localIds = shopDao.getProductsSync(limit = 10_000, offset = 0)
                .mapTo(mutableSetOf()) { it.id }
            var inserted = 0
            for (dto in serverProducts) {
                if (dto.id !in localIds) {
                    shopDao.insertProduct(
                        com.example.data.database.ProductEntity(
                            id = dto.id,
                            title = dto.title,
                            description = dto.description,
                            price = dto.price,
                            currency = dto.currency,
                            category = dto.category,
                            quantity = dto.quantity,
                            logoUri = dto.logoUri,
                            imagesUris = "",
                            reelsUri = "",
                            merchantId = dto.merchantId,
                            merchantName = dto.merchantName,
                            merchantPhone = ""
                        )
                    )
                    inserted++
                }
            }
            Timber.i("Synced ${serverProducts.size} products from server ($inserted new)")
        }
    }

    private suspend fun syncReels() {
        val response = AiApiClient.service.getReels(page = 1, limit = 200)
        if (response.isSuccessful) {
            val serverReels = response.body()?.reels ?: emptyList()
            // Guard: REPLACE would resurrect soft-deleted reels and reset dates.
            val localIds = shopDao.getAllReelsSync().mapTo(mutableSetOf()) { it.id }
            var inserted = 0
            for (dto in serverReels) {
                if (dto.id !in localIds) {
                    shopDao.insertReel(
                        com.example.data.database.ReelEntity(
                            id = dto.id,
                            productId = dto.productId,
                            videoUri = dto.videoUri,
                            description = dto.description,
                            viewsCount = dto.viewsCount,
                            likesCount = dto.likesCount,
                            merchantId = dto.merchantId,
                            merchantName = dto.merchantName,
                            merchantAvatar = dto.merchantAvatar
                        )
                    )
                    inserted++
                }
            }
            Timber.i("Synced ${serverReels.size} reels from server ($inserted new)")
        }
    }

    private suspend fun syncMerchants() {
        try {
            val response = AiApiClient.service.getUsers()
            if (response.isSuccessful) {
                val users = response.body()?.users ?: return
                // Never clobber the logged-in user's own richer local row.
                val myUserId = com.example.core.security.SecureStorage(applicationContext)
                    .getString(com.example.core.security.SecureStorage.KEY_USER_ID, null)
                for (u in users) {
                    if (!myUserId.isNullOrBlank() && u.id == myUserId) continue
                    shopDao.insertMerchant(
                        com.example.data.database.MerchantEntity(
                            id = u.id,
                            name = u.name,
                            phone = u.phone,
                            email = u.email,
                            avatarUri = u.avatarUri,
                            coverUri = u.coverUri,
                            followersCount = u.followersCount,
                            productsCount = u.productsCount,
                            reelsCount = u.reelsCount,
                            isVerified = u.isVerified,
                            hasSubscription = u.hasSubscription
                        )
                    )
                }
                Timber.i("Synced ${users.size} merchants from server")
            }
        } catch (e: Exception) {
            Timber.e(e, "syncMerchants failed")
        }
    }
}
