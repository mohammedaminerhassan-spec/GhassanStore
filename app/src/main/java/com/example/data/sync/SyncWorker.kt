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
                else -> { syncProducts(); syncReels() }
            }
            Result.success()
        } catch (e: Exception) {
            Timber.e(e, "SyncWorker failed")
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    private suspend fun syncProducts() {
        var page=1
        var total=0
        while(page<=10){
            val response = try { AiApiClient.service.getProducts(page = page, limit = 50) } catch(_:Exception){ break }
            if (!response.isSuccessful) break
            val serverProducts = response.body() ?: emptyList()
            if (serverProducts.isEmpty()) break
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
            total+=serverProducts.size
            if (serverProducts.size < 50) break
            page++
        }
        Timber.i("Synced $total products with paging (queue-friendly)")
        // Flush offline queue if any pending products
        flushOfflineQueue()
    }
    private suspend fun flushOfflineQueue(){
        try {
            val pending = shopDao.getProductsSync(limit=100, offset=0).filter { it.id.startsWith("local_") }
            for(p in pending){
                try { AiApiClient.service.createProductOnServer(com.example.data.ai.dto.CreateProductRequest(title=p.title, description=p.description, price=p.price, currency=p.currency, category=p.category, quantity=p.quantity, logoUri=p.logoUri)); } catch(_:Exception){}
            }
        } catch(_:Exception){}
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
}
