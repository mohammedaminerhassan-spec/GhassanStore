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
    // Only absolute server URLs may be written into the synced row: a local
    // path/content URI leaking through uploadToCdn would be stored as if it
    // were a public CDN URL and break for every other viewer.
    // M3: https-only, mirroring ProductStore/backend isAllowedPublicMediaUrl.
    // A bare http:// URL must never be written to (or sent from) a synced row.
    private fun isServerUrl(u: String): Boolean =
        u.startsWith("https://") ||
            u.startsWith("/uploads/") || u.startsWith("/api/v1/media/")
    suspend fun flushOfflineQueue(): Boolean = withContext(Dispatchers.IO) {
        var ok = true
        try {
            val pendingProducts = shopDao.getPendingLocalProducts(limit = 100)
            for (p in pendingProducts) {
                try {
                    // Placeholder logo sentinels (ProductStore writes
                    // "default_logo" when the user picked no logo) are NOT
                    // uploadable files: uploading them yielded "" forever
                    // and the local_ product retried uploads every sync
                    // cycle without ever being created. Treat as no logo.
                    val logoSource = p.logoUri.takeUnless {
                        it == "default_logo" || it == "placeholder" || it == "logo_store"
                    }.orEmpty()
                    val remoteLogo = if (logoSource.isNotBlank()) media.uploadToCdn(logoSource) else ""
                    val imageUris = p.imagesUris.split(",").filter {
                        it.isNotBlank() && it != "default_logo" && it != "placeholder"
                    }
                    val remoteImageUris = imageUris.map { media.uploadToCdn(it) }
                    val remoteImages = remoteImageUris.joinToString(",")
                    val remoteBarcode = if (p.barcodeImageUri.isNotBlank()) media.uploadToCdn(p.barcodeImageUri) else ""
                    val mediaUploadFailed =
                        (logoSource.isNotBlank() && !isServerUrl(remoteLogo)) ||
                        remoteImageUris.any { !isServerUrl(it) } ||
                        (p.barcodeImageUri.isNotBlank() && !isServerUrl(remoteBarcode))
                    if (mediaUploadFailed) {
                        // Keep the local product and all source files intact; the next sync retries.
                        ok = false
                        continue
                    }
                    // M3 write-back: persist the remote URLs onto the local_
                    // row BEFORE create, so a create failure retries only the
                    // create call instead of re-uploading every image each
                    // 15-min sync cycle. uploadToCdn returns http(s) URLs
                    // as-is, so already-remote values are a no-op here.
                    if ((remoteLogo.isNotBlank() && remoteLogo != p.logoUri) ||
                        (remoteImages.isNotBlank() && remoteImages != p.imagesUris) ||
                        (remoteBarcode.isNotBlank() && remoteBarcode != p.barcodeImageUri)) {
                        try {
                            shopDao.insertProduct(p.copy(
                                logoUri = remoteLogo.ifBlank { p.logoUri },
                                imagesUris = remoteImages.ifBlank { p.imagesUris },
                                barcodeImageUri = remoteBarcode.ifBlank { p.barcodeImageUri }
                            ))
                        } catch (_: Exception) { }
                    }
                    val localId = p.id
                    val serverId = if (localId.startsWith("local_")) localId.removePrefix("local_") else localId
                    val resp = aiApiService.createProductOnServer(
                        com.example.data.ai.dto.CreateProductRequest(
                            id = serverId,
                            title = p.title, description = p.description, price = p.price,
                            currency = p.currency, category = p.category, quantity = p.quantity,
                            // Preserve the previous server-visible placeholder
                            // when the product genuinely has no logo.
                            logoUri = remoteLogo.ifBlank { "default_logo" }, imagesUris = remoteImages,
                            merchantId = p.merchantId, merchantName = p.merchantName,
                            latitude = p.latitude, longitude = p.longitude,
                            address = p.address, commercialZone = p.commercialZone,
                            facebookLink = p.facebookLink, instagramLink = p.instagramLink,
                            whatsappNumber = p.whatsappNumber, barcodeValue = p.barcodeValue,
                            barcodeImageUri = remoteBarcode, barcodeType = p.barcodeType
                        )
                    )
                    if (!resp.isSuccessful && resp.code() != 409) { ok = false; continue }
                    val serverEntity = if (resp.isSuccessful) {
                        val created = resp.body()
                        val createdStatus = created?.moderationStatus?.trim()?.lowercase()
                            ?.takeIf { it == "approved" || it == "pending" || it == "rejected" }
                        // No `!!`: a server that returns a malformed/empty body
                        // must downgrade the local product to "unknown", not
                        // crash the sync worker and kill the app offline.
                        val isVisible = created != null && created.id == serverId &&
                            created.isVisible && createdStatus == "approved"
                        p.copy(
                            id = serverId,
                            logoUri = remoteLogo,
                            imagesUris = remoteImages,
                            barcodeImageUri = remoteBarcode,
                            isVisible = isVisible,
                            moderationStatus = createdStatus ?: "unknown"
                        )
                    } else {
                        val serverDto = runCatching { aiApiService.getProductById(serverId).body() }.getOrNull()
                        if (serverDto != null && p.merchantId.isNotBlank() &&
                            serverDto.merchantId.isNotBlank() && serverDto.merchantId != p.merchantId) {
                            // 409 against a product owned by someone else: keep
                            // the local row untouched instead of adopting the
                            // stranger's row over the user's pending product.
                            ok = false
                            continue
                        }
                        if (serverDto != null && serverDto.id.isNotBlank()) {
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
                        } else {
                            // The 409 could not be reconciled (GET failed):
                            // keep the local row exactly as-is for the next
                            // sync instead of remapping it to the server id
                            // with "unknown" status — that silently marked a
                            // possibly-uncreated product as synced.
                            ok = false
                            continue
                        }
                    }
                    // Atomic delete+insert+reel/outbox remap (was three
                    // separate phases; process death between delete and
                    // insert lost the local row until the next feed sync).
                    shopDao.remapLocalProduct(localId, serverEntity)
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
