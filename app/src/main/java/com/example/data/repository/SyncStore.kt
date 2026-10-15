package com.example.data.repository

import android.content.Context
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ShopDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SyncStore(
    private val shopDao: ShopDao,
    private val context: Context,
    private val aiApiService: AiApiService,
    private val session: SessionState,
    private val media: MediaStore
) {

    suspend fun flushOfflineQueue(): Boolean = withContext(Dispatchers.IO) {
        var ok = true
        try {

            val pendingProducts = shopDao.getProductsSync(limit = 1000, offset = 0)
                .filter { it.id.startsWith("local_") }
            for (p in pendingProducts) {
                try {
                    val remoteLogo = media.uploadToCdn(p.logoUri)
                    val remoteImages = if (p.imagesUris.isNotBlank()) {
                        p.imagesUris.split(",").filter { it.isNotBlank() }
                            .map { media.uploadToCdn(it) }
                            .joinToString(",")
                    } else ""
                    val remoteBarcode = if (p.barcodeImageUri.isNotBlank()) media.uploadToCdn(p.barcodeImageUri) else ""
                    // P2.3 FIX: Use stable serverId derived from localId to prevent duplicate
                    // products if previous request succeeded but response timed out.
                    val localId = p.id
                    val serverId = if (localId.startsWith("local_")) localId.removePrefix("local_") else localId

                    val resp = aiApiService.createProductOnServer(
                        com.example.data.ai.dto.CreateProductRequest(
                            id = serverId,
                            title = p.title, description = p.description, price = p.price,
                            currency = p.currency, category = p.category, quantity = p.quantity,
                            logoUri = remoteLogo, imagesUris = remoteImages,
                            merchantId = p.merchantId, merchantName = p.merchantName,
                            latitude = p.latitude, longitude = p.longitude,
                            address = p.address, commercialZone = p.commercialZone,
                            facebookLink = p.facebookLink, instagramLink = p.instagramLink,
                            whatsappNumber = p.whatsappNumber, barcodeValue = p.barcodeValue,
                            barcodeImageUri = remoteBarcode, barcodeType = p.barcodeType
                        )
                    )
                    // If successful OR 409 Conflict (already created on server in previous attempt)
                    if (!resp.isSuccessful && resp.code() != 409) { ok = false; continue }

                    shopDao.deleteProductById(localId)
                    shopDao.insertProduct(
                        p.copy(id = serverId, logoUri = remoteLogo, imagesUris = remoteImages, barcodeImageUri = remoteBarcode)
                    )

                    // P1.5 FIX: Update both ReelEntity AND ReelOutboxEntity so ReelUploadWorker
                    // uses the correct serverId and doesn't get rejected by the server.
                    val orphanedReels = shopDao.getAllReelsSync()
                        .filter { it.productId == localId }
                    for (reel in orphanedReels) {
                        try { shopDao.insertReel(reel.copy(productId = serverId)) } catch (_: Exception) { }
                    }
                    try {
                        shopDao.updateReelOutboxProductId(localId, serverId)
                    } catch (_: Exception) {}
                } catch (_: Exception) { ok = false }
            }
        } catch (_: Exception) { ok = false }

        // P1.4 FIX: Single source of truth. Ensure any local reels are tracked in
        // reel_outbox and processed by ReelUploadWorker via WorkManager, rather than
        // uploading them here in parallel and creating race conditions / duplicates.
        try {
            val unqueuedLocalReels = shopDao.getAllReelsSync(limit = 50)
                .filter { !isRemoteUri(it.videoUri) && it.videoUri.isNotBlank() }
            for (r in unqueuedLocalReels) {
                if (shopDao.getReelOutboxById(r.id) == null) {
                    shopDao.insertReelOutbox(
                        com.example.data.database.ReelOutboxEntity(
                            id = r.id,
                            productId = r.productId,
                            localVideoUri = r.videoUri,
                            description = r.description,
                            merchantId = r.merchantId,
                            merchantName = r.merchantName,
                            merchantAvatar = r.merchantAvatar,
                            status = "PENDING"
                        )
                    )
                }
            }
        } catch (_: Exception) { ok = false }
        ok
    }
}
