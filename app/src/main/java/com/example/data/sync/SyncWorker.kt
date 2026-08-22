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
            val serverProducts = response.body() ?: emptyList()
            for (dto in serverProducts) {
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
            }
            Timber.i("Synced ${serverProducts.size} products from server")
        }
    }

    private suspend fun syncReels() {
        val response = AiApiClient.service.getReels(page = 1, limit = 200)
        if (response.isSuccessful) {
            val serverReels = response.body() ?: emptyList()
            for (dto in serverReels) {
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
            }
            Timber.i("Synced ${serverReels.size} reels from server")
        }
    }

    private suspend fun syncMerchants() {
        try {
            val response = AiApiClient.service.getUsers()
            if (response.isSuccessful) {
                val users = response.body()?.users ?: return
                for (u in users) {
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
