package com.ghassanstore.app.data.repository
import android.content.Context
import com.ghassanstore.app.data.ai.remote.AiApiService
import com.ghassanstore.app.data.database.ShopDao
import com.ghassanstore.app.data.sync.SyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withPermit
class SyncStore(
    private val shopDao: ShopDao,
    private val context: Context,
    private val aiApiService: AiApiService,
    private val session: SessionState,
    private val media: MediaStore
) {
    private companion object {
        const val STALE_UPLOAD_MS = 30L * 60L * 1000L
        const val MAX_PRODUCT_ATTEMPTS = 20
    }
    private val flushMutex = Mutex()
    private fun isServerUrl(u: String): Boolean =
        u.startsWith("https://") ||
            (com.ghassanstore.app.BuildConfig.DEBUG && u.startsWith("http://")) ||
            u.startsWith("/uploads/") || u.startsWith("/api/v1/media/")
    private fun retryDelayMs(attempts: Int): Long {
        val exp = (1L shl attempts.coerceIn(0, 10)) * 60_000L
        return exp.coerceAtMost(6L * 60L * 60L * 1000L)
    }
    private suspend fun deferProduct(productId: String, attempts: Int) {
        val next = attempts + 1
        runCatching {
            shopDao.updateProductRetryState(
                productId, next,
                System.currentTimeMillis() + retryDelayMs(next)
            )
        }
    }
    suspend fun flushOfflineQueue(): Boolean = withContext(Dispatchers.IO) {
        if (!flushMutex.tryLock()) return@withContext true
        try {
            flushOfflineQueueLocked()
        } finally {
            flushMutex.unlock()
        }
    }
    private suspend fun flushOfflineQueueLocked(): Boolean = withContext(Dispatchers.IO) {
        var ok = true
        try {
            val activeOwner = session.currentUserValue()?.id
            val pendingProducts = if (activeOwner.isNullOrBlank()) {
                emptyList()
            } else {
                shopDao.getPendingLocalProductsForMerchant(activeOwner, limit = 100)
            }
            val now = System.currentTimeMillis()
            for (p in pendingProducts) {
                if (p.nextRetryAt > now || p.attemptCount >= MAX_PRODUCT_ATTEMPTS) continue
                try {
                    val logoSource = p.logoUri.takeUnless {
                        it == "default_logo" || it == "placeholder" || it == "logo_store"
                    }.orEmpty()
                    val semaphore = Semaphore(3)
                    val imageUris = p.imagesUris.split(",").filter {
                        it.isNotBlank() && it != "default_logo" && it != "placeholder"
                    }
                    val remoteImageUris: List<String> = coroutineScope {
                        imageUris.map { uri ->
                            async(Dispatchers.IO) {
                                semaphore.withPermit { media.uploadToCdn(uri) }
                            }
                        }.awaitAll()
                    }
                    val remoteLogo = if (logoSource.isNotBlank()) media.uploadToCdn(logoSource) else ""
                    val remoteImages = remoteImageUris.joinToString(",")
                    val remoteBarcode = if (p.barcodeImageUri.isNotBlank()) media.uploadToCdn(p.barcodeImageUri) else ""
                    val mediaUploadFailed =
                        (logoSource.isNotBlank() && !isServerUrl(remoteLogo)) ||
                        remoteImageUris.any { !isServerUrl(it) } ||
                        (p.barcodeImageUri.isNotBlank() && !isServerUrl(remoteBarcode))
                    if (mediaUploadFailed) {
                        ok = false
                        deferProduct(p.id, p.attemptCount)
                        continue
                    }
                    if ((remoteLogo.isNotBlank() && remoteLogo != p.logoUri) ||
                        (remoteImages.isNotBlank() && remoteImages != p.imagesUris) ||
                        (remoteBarcode.isNotBlank() && remoteBarcode != p.barcodeImageUri)) {
                        try {
                            shopDao.insertProduct(p.copy(
                                logoUri = remoteLogo.ifBlank { p.logoUri },
                                imagesUris = remoteImages.ifBlank { p.imagesUris },
                                barcodeImageUri = remoteBarcode.ifBlank { p.barcodeImageUri }
                            ))
                        } catch (e: Exception) {
                            android.util.Log.w("SyncStore", "media write-back failed product=${p.id}", e)
                            ok = false
                        }
                    }
                    val localId = p.id
                    val serverId = if (localId.startsWith("local_")) localId.removePrefix("local_") else localId
                    val resp = aiApiService.createProductOnServer(
                        com.ghassanstore.app.data.ai.dto.CreateProductRequest(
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
                    if (!resp.isSuccessful && resp.code() != 409) {
                        ok = false
                        deferProduct(p.id, p.attemptCount)
                        continue
                    }
                    val serverEntity = if (resp.isSuccessful) {
                        val created = resp.body()
                        val createdStatus = created?.moderationStatus?.trim()?.lowercase()
                            ?.takeIf { it == "approved" || it == "pending" || it == "rejected" }
                        val isVisible = created != null && created.id == serverId &&
                            created.isVisible && createdStatus == "approved"
                        p.copy(
                            id = serverId,
                            logoUri = remoteLogo,
                            imagesUris = remoteImages,
                            barcodeImageUri = remoteBarcode,
                            isVisible = isVisible,
                            moderationStatus = createdStatus ?: "unknown",
                            attemptCount = 0,
                            nextRetryAt = 0L
                        )
                    } else {
                        val serverDto = runCatching { aiApiService.getProductById(serverId).body() }.getOrNull()
                        if (serverDto != null && p.merchantId.isNotBlank() &&
                            serverDto.merchantId.isNotBlank() && serverDto.merchantId != p.merchantId) {
                            ok = false
                            deferProduct(p.id, p.attemptCount)
                            continue
                        }
                        if (serverDto != null && serverDto.id.isNotBlank()) {
                            com.ghassanstore.app.data.database.ProductEntity(
                                id = serverDto.id, title = serverDto.title, description = serverDto.description,
                                price = serverDto.price, currency = serverDto.currency, category = serverDto.category,
                                quantity = serverDto.quantity,
                                logoUri = remoteLogo.ifBlank { serverDto.logoUri },
                                imagesUris = remoteImages.ifBlank { serverDto.imagesUris },
                                reelsUri = p.reelsUri,
                                merchantId = serverDto.merchantId, merchantName = serverDto.merchantName,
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
                        } else {
                            ok = false
                            deferProduct(p.id, p.attemptCount)
                            continue
                        }
                    }
                    shopDao.remapLocalProduct(localId, serverEntity)
                    try {
                        for (outbox in shopDao.getReelOutboxForProduct(serverEntity.id)) {
                            if (outbox.status == "PENDING") {
                                SyncManager(context).enqueueReelUpload(outbox.id, replace = true)
                            }
                        }
                    } catch (_: Exception) {}
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    ok = false
                    deferProduct(p.id, p.attemptCount)
                }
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
                        com.ghassanstore.app.data.database.ReelOutboxEntity(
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
                    shopDao.resetStaleReelOutboxToPending(stuck.id)
                    SyncManager(context).enqueueReelUpload(stuck.id, replace = false)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { ok = false }
        ok
    }
}
