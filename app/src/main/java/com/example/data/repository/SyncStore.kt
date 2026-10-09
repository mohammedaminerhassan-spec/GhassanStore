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
                    val serverId = java.util.UUID.randomUUID().toString()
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
                    if (!resp.isSuccessful) { ok = false; continue }
                    val localId = p.id
                    shopDao.deleteProductById(localId)
                    shopDao.insertProduct(
                        p.copy(id = serverId, logoUri = remoteLogo, imagesUris = remoteImages, barcodeImageUri = remoteBarcode)
                    )

                    val orphanedReels = shopDao.getAllReelsSync()
                        .filter { it.productId == localId }
                    for (reel in orphanedReels) {
                        try { shopDao.insertReel(reel.copy(productId = serverId)) } catch (_: Exception) { }
                    }
                } catch (_: Exception) { ok = false }
            }
        } catch (_: Exception) { ok = false }
        try {

            val pendingReels = shopDao.getAllReelsSync(limit = 50)
                .filter { !isRemoteUri(it.videoUri) }
                .take(20)
            for (r in pendingReels) {
                try {
                    val videoUrl = media.uploadToCdn(r.videoUri)
                    if (videoUrl.isBlank() || !isRemoteUri(videoUrl)) { ok = false; continue }
                    val thumbUrl = if (r.thumbnailUri.isNotBlank() && r.thumbnailUri != r.videoUri) {
                        media.uploadToCdn(r.thumbnailUri).ifBlank { videoUrl }
                    } else videoUrl
                    val audioUrl = if (r.audioUri.isNotBlank() && !isRemoteUri(r.audioUri)) {
                        media.uploadToCdn(r.audioUri)
                    } else r.audioUri
                    val created = media.createReelOnServer(
                        reelId = r.id, productId = r.productId, videoUrl = videoUrl,
                        description = r.description, thumbnailUrl = thumbUrl, audioUrl = audioUrl
                    )
                    if (!created) { ok = false; continue }
                    try {
                        shopDao.insertReel(
                            r.copy(
                                videoUri = videoUrl,
                                thumbnailUri = thumbUrl,
                                audioUri = audioUrl
                            )
                        )
                    } catch (_: Exception) { }
                } catch (_: Exception) { ok = false }
            }
        } catch (_: Exception) { ok = false }
        ok
    }
}
