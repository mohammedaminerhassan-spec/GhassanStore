package com.example.data.repository
import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import com.example.core.security.SecureStorage
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ProductEntity
import com.example.data.database.ShopDao
import com.example.data.media.MediaStorage
import com.example.data.database.ReelEntity
import com.example.data.database.ReelOutboxEntity
import com.example.data.sync.SyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
/**
 * Number of products fetched per request.
 *
 * The feed is paginated: the app asks for one page at a time and only asks
 * for the next one when the user reaches the end of the list. Nothing ever
 * downloads the whole catalogue.
 */
data class ProductAddResult(
    val acceptedByServer: Boolean,
    val isVisible: Boolean,
    val moderationStatus: String,
    val savedLocally: Boolean
)

// Must match the backend's page cap (ProductController clamps limit to 40);
// asking for 50 silently produced 40-item pages.
private const val PRODUCT_PAGE_SIZE = 40

class ProductStore(
    private val shopDao: ShopDao,
    private val context: Context,
    private val secureStorage: SecureStorage,
    private val appScope: CoroutineScope,
    private val aiApiService: AiApiService,
    private val session: SessionState,
    private val media: MediaStore,
    private val orders: OrdersRepository
) {
    // Single-flight guard for loadMoreProducts: a fling-scroll can fire many
    // concurrent calls with the same stored cursor; without this each one
    // refetched the same page (and hammered a shedding backend, H1).
    private val loadMoreInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    // G-15: one mutex for the shared stored cursor across sync + loadMore.
    private val feedMutex = kotlinx.coroutines.sync.Mutex()
    // G-12: reject a second concurrent purchase of the same product.
    private val purchasesInFlight = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    fun getRecentProducts(limit: Int = 300): Flow<List<ProductEntity>> =
        shopDao.getRecentProducts(limit.coerceIn(1, 500))
    fun getPagedProducts(category: String, query: String = ""): Flow<PagingData<ProductEntity>> =
        Pager(
            config = PagingConfig(
                pageSize = 20,
                initialLoadSize = 20,
                prefetchDistance = 8,
                enablePlaceholders = false,
                maxSize = 180
            ),
            pagingSourceFactory = {
                when {
                    query.isNotBlank() -> shopDao.getPagedProductsByQuery(query.trim(), category)
                    category.isBlank() -> shopDao.getPagedAllProducts()
                    else -> shopDao.getPagedProductsByCategory(category)
                }
            }
        ).flow

    fun getAllProducts(): Flow<List<ProductEntity>> = shopDao.getAllProducts()
    fun getProductsByMerchant(merchantId: String): Flow<List<ProductEntity>> =
        shopDao.getProductsByMerchant(merchantId)
    suspend fun addProduct(
        title: String,
        description: String,
        category: String,
        quantity: Int,
        price: Double,
        currency: String,
        logoUri: String,
        imagesUris: String = "",
        reelsUri: String,
        merchantPhone: String? = null,
        latitude: Double = 0.0,
        longitude: Double = 0.0,
        address: String = "",
        commercialZone: String = "",
        facebookLink: String = "",
        instagramLink: String = "",
        whatsappNumber: String = "",
        barcodeValue: String = "",
        barcodeImageUri: String = "",
        barcodeType: String = ""
    ) = withContext(Dispatchers.IO) {
        val user = session.currentUserValue()
            ?: return@withContext ProductAddResult(false, false, "error", false)
        val productId = java.util.UUID.randomUUID().toString()
        val persistentLogoUri = if (logoUri.startsWith("content://")) {
            MediaStorage.copyUriToPersistent(context, Uri.parse(logoUri), "product_logo")
        } else logoUri
        val persistentImages = if (imagesUris.isNotBlank()) {
            imagesUris.split(",").filter { it.isNotBlank() }.joinToString(",") { uriStr ->
                if (uriStr.startsWith("content://")) {
                    MediaStorage.copyUriToPersistent(context, Uri.parse(uriStr), "product_img")
                } else uriStr
            }
        } else ""
        val persistentReelsUri = if (reelsUri.startsWith("content://")) {
            MediaStorage.copyUriToPersistent(context, Uri.parse(reelsUri), "product_reel")
        } else reelsUri
        val persistentBarcodeUri = if (barcodeImageUri.startsWith("content://") || barcodeImageUri.startsWith("file://")) {
            MediaStorage.copyUriToPersistent(context, Uri.parse(barcodeImageUri), "product_barcode")
        } else barcodeImageUri
        val product = ProductEntity(
            id = productId,
            title = title,
            description = description,
            category = category,
            quantity = quantity,
            price = price,
            currency = currency,
            logoUri = persistentLogoUri.ifEmpty { "default_logo" },
            imagesUris = persistentImages,
            reelsUri = persistentReelsUri,
            merchantId = user.id,
            merchantName = user.name,
            merchantPhone = merchantPhone?.takeIf { it.isNotBlank() } ?: user.phone,
            latitude = latitude,
            longitude = longitude,
            address = address,
            commercialZone = commercialZone,
            facebookLink = facebookLink,
            instagramLink = instagramLink,
            whatsappNumber = whatsappNumber,
            barcodeValue = barcodeValue,
            barcodeImageUri = persistentBarcodeUri,
            barcodeType = barcodeType
        )
        var confirmed = false
        var serverVisible = false
        var serverModerationStatus = "pending"
        var activeProductId = productId
        try {
            val token = com.example.core.security.TokenStore.getToken()
                ?: secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
            if (!token.isNullOrEmpty()) {
                // G-41-adjacent: gallery uploads run in parallel (bounded).
                val sourceImages = persistentImages.split(",").filter { it.isNotBlank() }
                val uploadSemaphore = kotlinx.coroutines.sync.Semaphore(3)
                val (remoteLogo, uploadedImages, remoteBarcode) = kotlinx.coroutines.coroutineScope {
                    val logoDeferred = kotlinx.coroutines.async(kotlinx.coroutines.Dispatchers.IO) {
                        uploadSemaphore.withPermit { if (persistentLogoUri.isNotBlank()) media.uploadToCdn(persistentLogoUri) else "" }
                    }
                    val imagesDeferred = kotlinx.coroutines.async(kotlinx.coroutines.Dispatchers.IO) {
                        sourceImages.map { uri ->
                            kotlinx.coroutines.async(kotlinx.coroutines.Dispatchers.IO) {
                                uploadSemaphore.withPermit { media.uploadToCdn(uri) }
                            }
                        }.let { kotlinx.coroutines.awaitAll(it) }
                    }
                    val barcodeDeferred = kotlinx.coroutines.async(kotlinx.coroutines.Dispatchers.IO) {
                        uploadSemaphore.withPermit { if (persistentBarcodeUri.isNotBlank()) media.uploadToCdn(persistentBarcodeUri) else "" }
                    }
                    Triple(logoDeferred.await(), imagesDeferred.await(), barcodeDeferred.await())
                }
                val remoteImages = uploadedImages.joinToString(",")
                fun isServerUrl(u: String): Boolean {
                    if (u.isBlank()) return false
                    // Keep this in sync with MediaCleanup::isAllowedPublicMediaUrl:
                    // public absolute URLs must use HTTPS, and local paths must
                    // be in the public products directory—not private/temp media.
                    return u.startsWith("https://") || u.startsWith("/uploads/products/")
                }
                val logoOk = persistentLogoUri.isBlank() || isServerUrl(remoteLogo)
                // Do not treat an entirely/partially failed gallery upload as an optional empty gallery.
                val imagesOk = sourceImages.isEmpty() || uploadedImages.size == sourceImages.size &&
                    uploadedImages.all { isServerUrl(it) }
                val barcodeOk = persistentBarcodeUri.isBlank() || isServerUrl(remoteBarcode)
                if (logoOk && imagesOk && barcodeOk) {
                    val resp = aiApiService.createProductOnServer(
                        com.example.data.ai.dto.CreateProductRequest(
                            id = productId,
                            title = title,
                            description = description,
                            price = price,
                            currency = currency,
                            category = category,
                            quantity = quantity,
                            logoUri = remoteLogo,
                            imagesUris = remoteImages,
                            merchantId = user.id,
                            merchantName = user.name,
                            latitude = latitude,
                            longitude = longitude,
                            address = address,
                            commercialZone = commercialZone,
                            facebookLink = facebookLink,
                            instagramLink = instagramLink,
                            whatsappNumber = whatsappNumber,
                            barcodeValue = barcodeValue,
                            barcodeImageUri = remoteBarcode,
                            barcodeType = barcodeType
                        )
                    )
                    if (resp.isSuccessful) {
                        val response = resp.body()
                        val responseStatus = response?.moderationStatus?.trim()?.lowercase()
                        if (response != null && response.id == productId &&
                            responseStatus != null &&
                            responseStatus in setOf("approved", "pending", "rejected")) {
                            serverModerationStatus = responseStatus
                            serverVisible = response.isVisible && serverModerationStatus == "approved"
                            val confirmedRow = product.copy(
                                logoUri = remoteLogo,
                                imagesUris = remoteImages,
                                barcodeImageUri = remoteBarcode,
                                isVisible = serverVisible,
                                moderationStatus = serverModerationStatus
                            ).resolved()
                            shopDao.insertProduct(confirmedRow)
                            confirmed = true
                        }
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { }
        var savedLocally = confirmed
        if (!confirmed) {
            val pendingId = "local_" + productId
            try {
                shopDao.insertProduct(product.copy(
                    id = pendingId,
                    isVisible = false,
                    moderationStatus = "pending"
                ))
                savedLocally = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // G-44: never claim savedLocally when the insert failed.
                android.util.Log.w("ProductStore", "pending product insert failed", e)
                savedLocally = false
            }
        }
        activeProductId = if (confirmed) productId else "local_$productId"
        // Atomic counter (M-08) + session mirror.
        runCatching { shopDao.incrementMerchantProducts(user.id) }
        val updatedUser = user.copy(productsCount = user.productsCount + 1)
        session.setCurrentUser(updatedUser)
        if (persistentReelsUri.isNotEmpty()) {
            val reelId = java.util.UUID.randomUUID().toString()
            val reel = ReelEntity(
                id = reelId,
                productId = activeProductId,
                videoUri = persistentReelsUri,
                description = description.take(120),
                viewsCount = 0,
                likesCount = 0,
                merchantId = user.id,
                merchantName = user.name,
                merchantAvatar = user.avatarUri,
                isVisible = false
            )
            shopDao.insertReel(reel)
            shopDao.insertReelOutbox(
                ReelOutboxEntity(
                    id = reelId,
                    productId = activeProductId,
                    localVideoUri = persistentReelsUri,
                    description = description.take(120),
                    merchantId = user.id,
                    merchantName = user.name,
                    merchantAvatar = user.avatarUri,
                    status = "PENDING"
                )
            )
            SyncManager(context).enqueueReelUpload(reelId)
            runCatching { shopDao.incrementMerchantReels(user.id) }
            val finalUser = updatedUser.copy(reelsCount = updatedUser.reelsCount + 1)
            session.setCurrentUser(finalUser)
        }
        ProductAddResult(
            acceptedByServer = confirmed,
            isVisible = confirmed && serverVisible,
            moderationStatus = if (confirmed) serverModerationStatus else "pending",
            savedLocally = savedLocally
        )
    }
    suspend fun updateProduct(product: ProductEntity): Boolean = withContext(Dispatchers.IO) {
        // An offline-created product has no server row yet: updating it through
        // the API with a "local_" id always failed. Keep the edit in Room; the
        // pending upload syncs the current row.
        if (product.id.startsWith("local_")) {
            // G-28: copy picked media to persistent storage first — a raw
            // content:// grant may be revoked before the offline flush runs.
            fun persistent(uri: String, tag: String): String =
                if (uri.startsWith("content://") || uri.startsWith("file://")) {
                    MediaStorage.copyUriToPersistent(context, Uri.parse(uri), tag)
                } else uri
            val persistentProduct = product.copy(
                logoUri = persistent(product.logoUri, "product_logo"),
                imagesUris = product.imagesUris.split(",").filter { it.isNotBlank() }
                    .joinToString(",") { persistent(it.trim(), "product_img") },
                reelsUri = persistent(product.reelsUri, "product_reel"),
                barcodeImageUri = persistent(product.barcodeImageUri, "product_barcode")
            )
            return@withContext try {
                shopDao.insertProduct(persistentProduct)
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
        // A freshly picked image is still content:// or file:// : upload it
        // first so a device-local URI never reaches the server database where
        // no other user could render it.
        var remoteLogo = product.logoUri
        if (remoteLogo.startsWith("content://") || remoteLogo.startsWith("file://")) {
            remoteLogo = media.uploadToCdn(remoteLogo)
            if (remoteLogo.isBlank()) return@withContext false
        }
        val remoteImageParts = mutableListOf<String>()
        for (part in product.imagesUris.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
            val remote = if (part.startsWith("content://") || part.startsWith("file://"))
                media.uploadToCdn(part) else part
            if (remote.isBlank()) return@withContext false
            remoteImageParts.add(remote)
        }
        var remoteBarcode = product.barcodeImageUri
        if (remoteBarcode.startsWith("content://") || remoteBarcode.startsWith("file://")) {
            remoteBarcode = media.uploadToCdn(remoteBarcode)
            if (remoteBarcode.isBlank()) return@withContext false
        }
        val responseState = try {
            val body = com.example.data.ai.dto.UpdateProductRequest(
                title = product.title,
                description = product.description,
                category = product.category,
                price = product.price,
                quantity = product.quantity,
                logoUri = remoteLogo,
                imagesUris = remoteImageParts.joinToString(","),
                latitude = product.latitude,
                longitude = product.longitude,
                address = product.address,
                commercialZone = product.commercialZone,
                facebookLink = product.facebookLink,
                instagramLink = product.instagramLink,
                whatsappNumber = product.whatsappNumber,
                barcodeValue = product.barcodeValue,
                barcodeImageUri = remoteBarcode,
                barcodeType = product.barcodeType
            )
            val resp = aiApiService.updateProductOnServer(product.id, body)
            if (!resp.isSuccessful) null else resp.body()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { null }
        if (responseState == null) return@withContext false
        try {
            val returnedStatus = responseState.moderationStatus?.trim()?.lowercase()
                ?.takeIf { it == "approved" || it == "pending" || it == "rejected" }
            val visibleFromServer = responseState.isVisible ?: product.isVisible
            val statusFromServer = returnedStatus
                ?: if (!visibleFromServer) "pending" else product.moderationStatus
            shopDao.insertProduct(product.copy(
                logoUri = remoteLogo,
                imagesUris = remoteImageParts.joinToString(","),
                barcodeImageUri = remoteBarcode,
                isVisible = visibleFromServer && statusFromServer == "approved",
                moderationStatus = statusFromServer
            ).resolved())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ProductStore", "updateProduct local insert failed", e)
            return@withContext false
        }
        true
    }
    suspend fun purchaseProduct(id: String, count: Int): Boolean {
        if (id.isBlank() || count < 1) return false
        // G-12: one in-flight purchase per product (double-tap guard), and a
        // per-buy-session retry token so OrdersRepository can dedupe a retry
        // of THIS purchase instead of minting a second server order.
        if (!purchasesInFlight.add(id)) return false
        try {
            return purchaseProductLocked(id, count)
        } finally {
            purchasesInFlight.remove(id)
        }
    }
    private suspend fun purchaseProductLocked(id: String, count: Int): Boolean {
        return try {
            val product = shopDao.getProductById(id) ?: fetchProductById(id) ?: return false
            val submitted = orders.submitOrder(
                product, count, requireServer = true,
                retryToken = java.util.UUID.randomUUID().toString()
            )
            if (submitted.isFailure) return false
            try {
                val resp = aiApiService.getProductById(id)
                if (resp.isSuccessful) {
                    resp.body()?.let { dto ->
                        if (dto.id.isNotBlank()) {
                            val entity = com.example.data.database.ProductEntity(
                                id = dto.id,
                                title = dto.title,
                                description = dto.description,
                                price = dto.price,
                                currency = dto.currency,
                                category = dto.category,
                                quantity = dto.quantity,
                                logoUri = dto.logoUri,
                                imagesUris = dto.imagesUris,
                                reelsUri = dto.reelsUri,
                                merchantId = dto.merchantId,
                                merchantName = dto.merchantName,
                                merchantPhone = dto.merchantPhone,
                                likes = dto.likes,
                                rating = dto.rating,
                                dateAdded = if (dto.dateAdded != 0L) dto.dateAdded else System.currentTimeMillis(),
                                latitude = dto.latitude,
                                longitude = dto.longitude,
                                address = dto.address,
                                commercialZone = dto.commercialZone,
                                facebookLink = dto.facebookLink,
                                instagramLink = dto.instagramLink,
                                whatsappNumber = dto.whatsappNumber,
                                barcodeValue = dto.barcodeValue,
                                barcodeImageUri = dto.barcodeImageUri,
                                barcodeType = dto.barcodeType,
                                isVisible = dto.isVisible ?: false,
                                moderationStatus = dto.moderationStatus ?: "unknown"
                            ).resolved()
                            shopDao.insertProduct(entity)
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {}
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { false }
    }
    suspend fun fetchProductById(productId: String): com.example.data.database.ProductEntity? {
        if (productId.isBlank()) return null
        // The feed endpoint truncates the marketing description to keep the
        // page small, so the locally cached copy can be a shortened one. The
        // detail endpoint returns the complete text, therefore it is always
        // consulted first and the local copy is only the offline fallback.
        val local = shopDao.getProductById(productId)
        // local_ rows never existed server-side: asking the API for one only
        // buys a guaranteed 404 (seen in nginx logs) and delays the offline
        // copy. Serve the local row directly.
        if (productId.startsWith("local_")) return local
        return try {
            val response = aiApiService.getProductById(productId)
            if (!response.isSuccessful) {
                // H3: a definitive 404 means the product was deleted
                // server-side (owner/moderator). Reconcile by deleting the
                // local ghost instead of serving it forever. local_ rows
                // never existed server-side, so they are exempt.
                if (response.code() == 404 && !productId.startsWith("local_")) {
                    // G-29: cascade — its reels/outbox/comments must not outlive it.
                    cancelProductReelUploads(productId)
                    try { shopDao.deleteProductCascade(productId) } catch (_: Exception) {}
                    return null
                }
                return local
            }
            val dto = response.body() ?: return local
            if (dto.id.isBlank()) return local
            val entity = com.example.data.database.ProductEntity(
                id = dto.id,
                title = dto.title,
                description = dto.description,
                price = dto.price,
                currency = dto.currency,
                category = dto.category,
                quantity = dto.quantity,
                logoUri = dto.logoUri,
                imagesUris = dto.imagesUris,
                reelsUri = dto.reelsUri,
                merchantId = dto.merchantId,
                merchantName = dto.merchantName,
                merchantPhone = dto.merchantPhone,
                likes = dto.likes,
                rating = dto.rating,
                dateAdded = if (dto.dateAdded != 0L) dto.dateAdded else System.currentTimeMillis(),
                latitude = dto.latitude,
                longitude = dto.longitude,
                address = dto.address,
                commercialZone = dto.commercialZone,
                facebookLink = dto.facebookLink,
                instagramLink = dto.instagramLink,
                whatsappNumber = dto.whatsappNumber,
                barcodeValue = dto.barcodeValue,
                barcodeImageUri = dto.barcodeImageUri,
                barcodeType = dto.barcodeType,
                isVisible = dto.isVisible ?: false,
                moderationStatus = dto.moderationStatus ?: "unknown"
            ).resolved()
            shopDao.insertProduct(entity)
            entity
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { local }
    }
    private suspend fun cancelProductReelUploads(productId: String) {
        try {
            val manager = SyncManager(context)
            shopDao.getReelsByProductId(productId).forEach { manager.cancelReelUpload(it.id) }
        } catch (_: Exception) {}
    }
    suspend fun deleteProduct(id: String): Boolean {
        val user = session.currentUserValue()
        if (id.startsWith("local_")) {
            // Never reached the server (offline-created): a server DELETE
            // would 404 forever and the row could never be removed.
            cancelProductReelUploads(id)
            shopDao.deleteProductCascade(id)
            if (user != null) {
                runCatching { shopDao.decrementMerchantProducts(user.id) }
                val updated = user.copy(productsCount = (user.productsCount - 1).coerceAtLeast(0))
                session.setCurrentUser(updated)
            }
            return true
        }
        val deleteResponse = try {
            aiApiService.deleteProductOnServer(id)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { null }
        val deletedOnServer = deleteResponse?.isSuccessful == true
        if (!deletedOnServer) {
            // G-29: a definitive 404 still reconciles the local ghost.
            if (deleteResponse?.code() == 404) {
                cancelProductReelUploads(id)
                shopDao.deleteProductCascade(id)
                return true
            }
            // Offline / server error: keep the local row so the user can retry.
            return false
        }
        cancelProductReelUploads(id)
        shopDao.deleteProductCascade(id)
        if (user != null) {
            runCatching { shopDao.decrementMerchantProducts(user.id) }
            val updated = user.copy(productsCount = (user.productsCount - 1).coerceAtLeast(0))
            session.setCurrentUser(updated)
        }
        return true
    }
    suspend fun syncProductsFromServer(
        maxPages: Int = 1,
        preserveCursor: Boolean = false
    ): Boolean = feedMutex.withLock { syncProductsLocked(maxPages, preserveCursor) }

    private suspend fun syncProductsLocked(
        maxPages: Int = 1,
        preserveCursor: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            // Background refresh should update the newest page without resetting
            // the user's scroll position to page two (which can stall the local pager).
            val preserveExistingCursor = preserveCursor && session.hasCursorState("products")
            var cursor: String? = null
            var pageCount = 0
            var hasMore = true
            // H3 ghost-sweep bookkeeping (non-preserved path only): ids the
            // server actually returned + the oldest fetched dateAdded bound.
            val fetchedIds = mutableListOf<String>()
            var minFetchedDateAdded = Long.MAX_VALUE
            var maxFetchedDateAdded = 0L
            while (hasMore && pageCount++ < maxPages) {
                val response = try {
                    aiApiService.getProducts(page = null, limit = PRODUCT_PAGE_SIZE, cursor = cursor)
                } catch (e: java.io.IOException) {
                    return@withContext false
                }
                if (!response.isSuccessful) {
                    if (response.code() == 404) break
                    return@withContext false
                }
                val serverProducts = response.body() ?: break
                if (serverProducts.isEmpty()) {
                    if (!preserveExistingCursor) session.storeCursor("products", null)
                    break
                }
                upsertProductPage(serverProducts)
                if (!preserveExistingCursor) {
                    fetchedIds.addAll(serverProducts.mapNotNull { it.id.takeIf { id -> id.isNotBlank() } })
                    serverProducts.forEach { dto ->
                        if (dto.dateAdded in 1 until minFetchedDateAdded) minFetchedDateAdded = dto.dateAdded
                        if (dto.dateAdded > maxFetchedDateAdded) maxFetchedDateAdded = dto.dateAdded
                    }
                }
                val (nextCursor, more) = parseCursorHeaders(response.headers())
                cursor = nextCursor
                hasMore = more && cursor != null && serverProducts.isNotEmpty()
                if (!preserveExistingCursor) session.storeCursor("products", if (hasMore) cursor else null)
                if (!hasMore) break
                kotlinx.coroutines.delay(50)
            }
            // G-05: reconcile ONLY rows inside the fetched date window —
            // rows older than the window were never compared to the server
            // (paged-in history must survive a fresh page-1 refresh).
            if (!preserveExistingCursor && fetchedIds.isNotEmpty() && minFetchedDateAdded != Long.MAX_VALUE && maxFetchedDateAdded >= minFetchedDateAdded) {
                try {
                    shopDao.deleteGhostProductsInWindow(fetchedIds.distinct(), minFetchedDateAdded, maxFetchedDateAdded)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                  catch (_: Exception) { }
            }
            true
        } catch (e: java.io.IOException) { false }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
    }

    /**
     * Requests the NEXT page of the feed and appends it to the local
     * database.
     *
     * The catalogue is paginated on purpose. The app never downloads the
     * whole catalogue: it asks for one more page when the user reaches the
     * end of the list. That keeps the phone light and, more importantly,
     * stops every user from pulling thousands of rows from the server at
     * the same moment.
     */
    fun hasMoreProductsPages(): Boolean = session.getStoredCursor("products") != null
    suspend fun loadMoreProducts(): Boolean = feedMutex.withLock { loadMoreProductsLocked() }

    private suspend fun loadMoreProductsLocked(): Boolean = withContext(Dispatchers.IO) {
        if (!loadMoreInFlight.compareAndSet(false, true)) return@withContext false
        try {
        val cursor = session.getStoredCursor("products") ?: return@withContext false
        try {
            val response = aiApiService.getProducts(page = null, limit = PRODUCT_PAGE_SIZE, cursor = cursor)
            if (!response.isSuccessful) {
                if (response.code() == 404) session.storeCursor("products", null)
                return@withContext false
            }
            val dtos = response.body() ?: return@withContext false
            val (nextCursor, more) = parseCursorHeaders(response.headers())
            if (dtos.isEmpty()) {
                session.storeCursor("products", null)
                return@withContext false
            }
            upsertProductPage(dtos)
            if (!more || nextCursor.isNullOrBlank()) {
                session.storeCursor("products", null)
                return@withContext false
            }
            session.storeCursor("products", nextCursor)
            true
        } catch (e: java.io.IOException) { false }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
        } finally {
            loadMoreInFlight.set(false)
        }
    }

    /**
     * Stores one page of server products in the local database. Shared by
     * the background sync and by the "load more" pagination.
     */
    private suspend fun upsertProductPage(serverProducts: List<com.example.data.ai.dto.ProductSyncDto>) {
        if (serverProducts.isEmpty()) return
        val db = com.example.data.database.ShopDatabase.getDatabase(context)
        db.withTransaction {
            val existingById = shopDao.getProductsByIds(serverProducts.map { it.id })
                .associateBy { it.id }
            for (dto in serverProducts) {
                val existing = existingById[dto.id]
                if (existing == null) {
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
                            imagesUris = dto.imagesUris,
                            reelsUri = dto.reelsUri,
                            merchantId = dto.merchantId,
                            merchantName = dto.merchantName,
                            merchantPhone = dto.merchantPhone,
                            likes = dto.likes,
                            rating = dto.rating,
                            dateAdded = if (dto.dateAdded != 0L) dto.dateAdded else System.currentTimeMillis(),
                            latitude = dto.latitude,
                            longitude = dto.longitude,
                            address = dto.address,
                            commercialZone = dto.commercialZone,
                            facebookLink = dto.facebookLink,
                            instagramLink = dto.instagramLink,
                            whatsappNumber = dto.whatsappNumber,
                            barcodeValue = dto.barcodeValue,
                            barcodeImageUri = dto.barcodeImageUri,
                            barcodeType = dto.barcodeType,
                            isVisible = dto.isVisible ?: false,
                            moderationStatus = dto.moderationStatus ?: "unknown"
                        ).resolved()
                    )
                } else {
                    shopDao.insertProduct(existing.copy(
                        title = dto.title.ifBlank { existing.title },
                        // A truncated feed description must never
                        // overwrite the complete one that the
                        // detail endpoint already delivered.
                        description = if (
                            dto.descriptionTruncated && existing.description.isNotBlank()
                        ) existing.description else dto.description.ifBlank { existing.description },
                        price = dto.price,
                        currency = dto.currency.ifBlank { existing.currency },
                        category = dto.category.ifBlank { existing.category },
                        quantity = dto.quantity,
                        logoUri = dto.logoUri.ifBlank { existing.logoUri },
                        imagesUris = dto.imagesUris.ifBlank { existing.imagesUris },
                        reelsUri = dto.reelsUri.ifBlank { existing.reelsUri },
                        // M-15: merchant identity is server-authoritative.
                        merchantId = dto.merchantId.takeIf { it.isNotBlank() } ?: existing.merchantId,
                        merchantName = dto.merchantName.ifBlank { existing.merchantName },
                        merchantPhone = dto.merchantPhone.ifBlank { existing.merchantPhone },
                        likes = dto.likes, rating = dto.rating,
                        latitude = dto.latitude.takeIf { it != 0.0 } ?: existing.latitude,
                        longitude = dto.longitude.takeIf { it != 0.0 } ?: existing.longitude,
                        address = dto.address.ifBlank { existing.address },
                        commercialZone = dto.commercialZone.ifBlank { existing.commercialZone },
                        facebookLink = dto.facebookLink.ifBlank { existing.facebookLink },
                        instagramLink = dto.instagramLink.ifBlank { existing.instagramLink },
                        whatsappNumber = dto.whatsappNumber.ifBlank { existing.whatsappNumber },
                        barcodeValue = dto.barcodeValue.ifBlank { existing.barcodeValue },
                        barcodeImageUri = dto.barcodeImageUri.ifBlank { existing.barcodeImageUri },
                        barcodeType = dto.barcodeType.ifBlank { existing.barcodeType },
                        isVisible = dto.isVisible ?: existing.isVisible,
                        moderationStatus = dto.moderationStatus ?: existing.moderationStatus
                    ).resolved())
                }
            }
        }
    }

    // Legacy signature kept for existing callers (M-14): errors collapse to
    // empty+null. New callers should use fetchCatalogProductsDetailed.
    suspend fun fetchCatalogProducts(
        category: String?,
        search: String?,
        cursor: String? = null
    ): Pair<List<com.example.data.database.ProductEntity>, String?> =
        fetchCatalogProductsDetailed(category, search, cursor)
            .getOrElse { e ->
                android.util.Log.w("ProductStore", "fetchCatalogProducts failed", e)
                emptyList<com.example.data.database.ProductEntity>() to null
            }

    suspend fun fetchCatalogProductsDetailed(
        category: String?,
        search: String?,
        cursor: String? = null
    ): Result<Pair<List<com.example.data.database.ProductEntity>, String?>> = withContext(Dispatchers.IO) {
        try {
            val cleanCat = category?.trim()?.takeIf { it.isNotEmpty() && it != "الكل" }
            val cleanSearch = search?.trim()?.takeIf { it.isNotEmpty() }
            val response = aiApiService.getProducts(
                page = null,
                limit = PRODUCT_PAGE_SIZE,
                cursor = cursor,
                category = cleanCat,
                search = cleanSearch
            )
            if (!response.isSuccessful) {
                val retryAfter = parseRetryAfterSeconds(response.headers())
                return@withContext Result.failure(
                    IllegalStateException("HTTP ${response.code()}" + if (retryAfter != null) " retry-after=${retryAfter}s" else "")
                )
            }
            val dtos = response.body() ?: return@withContext Result.failure(IllegalStateException("HTTP empty body"))
            val (nextCursor, more) = parseCursorHeaders(response.headers())
            upsertProductPage(dtos)
            val entities = dtos.map { dto ->
                com.example.data.database.ProductEntity(
                    id = dto.id,
                    title = dto.title,
                    description = dto.description,
                    price = dto.price,
                    currency = dto.currency,
                    category = dto.category,
                    quantity = dto.quantity,
                    logoUri = dto.logoUri,
                    imagesUris = dto.imagesUris,
                    reelsUri = dto.reelsUri,
                    merchantId = dto.merchantId,
                    merchantName = dto.merchantName,
                    merchantPhone = dto.merchantPhone,
                    likes = dto.likes,
                    rating = dto.rating,
                    dateAdded = if (dto.dateAdded != 0L) dto.dateAdded else System.currentTimeMillis(),
                    latitude = dto.latitude,
                    longitude = dto.longitude,
                    address = dto.address,
                    commercialZone = dto.commercialZone,
                    facebookLink = dto.facebookLink,
                    instagramLink = dto.instagramLink,
                    whatsappNumber = dto.whatsappNumber,
                    barcodeValue = dto.barcodeValue,
                    barcodeImageUri = dto.barcodeImageUri,
                    barcodeType = dto.barcodeType,
                    isVisible = dto.isVisible ?: false,
                    moderationStatus = dto.moderationStatus ?: "unknown"
                ).resolved()
            }
            Result.success(entities to (if (more) nextCursor else null))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
