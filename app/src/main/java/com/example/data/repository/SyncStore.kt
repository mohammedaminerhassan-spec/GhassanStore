package com.example.data.repository
import android.content.Context
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ShopDao
import com.example.data.sync.SyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
class SyncStore(
    private val shopDao: ShopDao,
    private val context: Context,
    private val aiApiService: AiApiService,
    private val session: SessionState,
    private val media: MediaStore
) {
    private companion object {
        const val STALE_UPLOAD_MS = 15L * 60L * 1000L
    }
    suspend fun flushOfflineQueue(): Boolean = withContext(Dispatchers.IO) {
        var ok = true
        try {
            val pendingProducts = shopDao.getPendingLocalProducts(limit = 100)
            for (p in pendingProducts) {
                try {
                    val remoteLogo = if (p.logoUri.isNotBlank()) media.uploadToCdn(p.logoUri) else ""
                    val imageUris = p.imagesUris.split(",").filter { it.isNotBlank() }
                    val remoteImageUris = imageUris.map { media.uploadToCdn(it) }
                    val remoteImages = remoteImageUris.joinToString(",")
                    val remoteBarcode = if (p.barcodeImageUri.isNotBlank()) media.uploadToCdn(p.barcodeImageUri) else ""
                    val mediaUploadFailed =
                        (p.logoUri.isNotBlank() && remoteLogo.isBlank()) ||
                        remoteImageUris.any { it.isBlank() } ||
                        (p.barcodeImageUri.isNotBlank() && remoteBarcode.isBlank())
                    if (mediaUploadFailed) {
                        // Keep the local product and all source files intact; the next sync retries.
                        ok = false
                        continue
                    }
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
                    if (!resp.isSuccessful && resp.code() != 409) { ok = false; continue }
                    shopDao.deleteProductById(localId)
                    if (resp.isSuccessful) {
                        val created = resp.body()
                        val createdStatus = created?.moderationStatus?.trim()?.lowercase()
                            ?.takeIf { it == "approved" || it == "pending" || it == "rejected" }
                        // No `!!`: a server that returns a malformed/empty body
                        // must downgrade the local product to "unknown", not
                        // crash the sync worker and kill the app offline.
                        val isVisible = created != null && created.id == serverId &&
                            created.isVisible && createdStatus == "approved"
                        shopDao.insertProduct(
                            p.copy(
                                id = serverId,
                                logoUri = remoteLogo,
                                imagesUris = remoteImages,
                                barcodeImageUri = remoteBarcode,
                                isVisible = isVisible,
                                moderationStatus = createdStatus ?: "unknown"
                            )
                        )
                    } else {
                        val serverDto = runCatching { aiApiService.getProductById(serverId).body() }.getOrNull()
                        if (serverDto != null && serverDto.id.isNotBlank()) {
                            shopDao.insertProduct(
                                com.example.data.database.ProductEntity(
                                    id = serverDto.id, title = serverDto.title, description = serverDto.description,
                                    price = serverDto.price, currency = serverDto.currency, category = serverDto.category,
                                    quantity = serverDto.quantity,
                                    logoUri = remoteLogo.ifBlank { serverDto.logoUri },
                                    imagesUris = remoteImages.ifBlank { serverDto.imagesUris },
                                    reelsUri = "", merchantId = serverDto.merchantId, merchantName = serverDto.merchantName,
                                    merchantPhone = serverDto.merchantPhone, likes = serverDto.likes, rating = serverDto.rating,
                                    dateAdded = if (serverDto.dateAdded != 0L) serverDto.dateAdded else p.dateAdded,
                                    latitude = serverDto.latitude, longitude = serverDto.longitude, address = serverDto.address,
                                    commercialZone = serverDto.commercialZone, facebookLink = serverDto.facebookLink,
                                    instagramLink = serverDto.instagramLink, whatsappNumber = serverDto.whatsappNumber,
                                    barcodeValue = serverDto.barcodeValue,
                                    barcodeImageUri = remoteBarcode.ifBlank { serverDto.barcodeImageUri },
                                    barcodeType = serverDto.barcodeType,
                                    isVisible = (serverDto.isVisible ?: false) && serverDto.moderationStatus == "approved",
                                    moderationStatus = serverDto.moderationStatus
                                        .takeIf { it == "approved" || it == "pending" || it == "rejected" }
                                        ?: "unknown"
                                ).resolved()
                            )
                        } else {
                            shopDao.insertProduct(
                                p.copy(
                                    id = serverId,
                                    logoUri = remoteLogo,
                                    imagesUris = remoteImages,
                                    barcodeImageUri = remoteBarcode,
                                    isVisible = false,
                                    moderationStatus = "unknown"
                                )
                            )
                        }
                    }
                    val orphanedReels = shopDao.getReelsByProductId(localId, limit = 500)
                    for (reel in orphanedReels) {
                        try {
                            shopDao.insertReel(reel.copy(productId = serverId))
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) { }
                    }
                    try {
                        shopDao.updateReelOutboxProductId(localId, serverId)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {}
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) { ok = false }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { ok = false }
        try {
            val activeOwner = session.currentUserValue()?.id
            if (!activeOwner.isNullOrBlank()) {
                val unqueuedLocalReels = shopDao.getLocalReelsNeedingOutbox(activeOwner, limit = 500)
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
                    SyncManager(context).enqueueReelUpload(r.id)
                }
                val staleCutoff = System.currentTimeMillis() - STALE_UPLOAD_MS
                for (stuck in shopDao.getStaleReelOutboxForMerchant(activeOwner, staleCutoff, limit = 100)) {
                    shopDao.resetReelOutboxToPending(stuck.id)
                    SyncManager(context).enqueueReelUpload(stuck.id, replace = true)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { ok = false }
        ok
    }
}
