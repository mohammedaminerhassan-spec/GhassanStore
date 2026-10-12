package com.example.data.repository

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.example.core.security.SecureStorage
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ProductEntity
import com.example.data.database.ShopDao
import com.example.data.media.MediaStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
        val user = session.currentUserValue() ?: return@withContext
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

        appScope.launch(Dispatchers.IO) {
            var confirmed = false
            try {
                val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
                if (token.isNullOrEmpty()) return@launch
                val remoteLogo = media.uploadToCdn(persistentLogoUri)
                val remoteImages = if (persistentImages.isNotBlank()) {
                    persistentImages.split(",").filter { it.isNotBlank() }
                        .map { media.uploadToCdn(it) }
                        .joinToString(",")
                } else ""
                val remoteBarcode = if (persistentBarcodeUri.isNotBlank()) media.uploadToCdn(persistentBarcodeUri) else ""

                fun isServerUrl(u: String): Boolean {
                    if (u.isBlank()) return true
                    return u.startsWith("http://") || u.startsWith("https://") ||
                        u.startsWith("/uploads/") || u.startsWith("/api/v1/media/")
                }
                val logoOk = isServerUrl(remoteLogo)
                val imagesOk = remoteImages.split(",").filter { it.isNotBlank() }.all { isServerUrl(it) }
                val barcodeOk = isServerUrl(remoteBarcode)
                if (!logoOk || !imagesOk || !barcodeOk) {

                    throw IllegalStateException("media upload failed")
                }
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

                    val confirmedRow = product.copy(logoUri = remoteLogo, imagesUris = remoteImages, barcodeImageUri = remoteBarcode).resolved()
                    shopDao.insertProduct(confirmedRow)
                    confirmed = true
                }
            } catch (_: Exception) { }

            if (!confirmed) {
                try {
                    val pendingId = "local_" + productId.replace("-", "").take(12)
                    shopDao.insertProduct(product.copy(id = pendingId))
                } catch (_: Exception) { }
            }
        }

        val updatedUser = user.copy(productsCount = user.productsCount + 1)
        shopDao.insertMerchant(updatedUser)
        session.setCurrentUser(updatedUser)

        if (persistentReelsUri.isNotEmpty()) {
            val reelId = java.util.UUID.randomUUID().toString()
            val reel = com.example.data.database.ReelEntity(
                id = reelId,
                productId = productId,
                videoUri = persistentReelsUri,
                description = description.take(120),
                viewsCount = 0,
                likesCount = 0,
                merchantId = user.id,
                merchantName = user.name,
                merchantAvatar = user.avatarUri
            )
            shopDao.insertReel(reel)

            val finalUser = updatedUser.copy(reelsCount = updatedUser.reelsCount + 1)
            shopDao.insertMerchant(finalUser)
            session.setCurrentUser(finalUser)
        }
    }

    suspend fun updateProduct(product: ProductEntity): Boolean = withContext(Dispatchers.IO) {
        val serverOk = try {
            val body = com.example.data.ai.dto.UpdateProductRequest(
                title = product.title,
                description = product.description,
                category = product.category,
                price = product.price,
                quantity = product.quantity,
                logoUri = product.logoUri,
                imagesUris = product.imagesUris
            )
            val resp = aiApiService.updateProductOnServer(product.id, body)
            resp.isSuccessful
        } catch (_: Exception) { false }
        if (!serverOk) return@withContext false

        try {
            val fresh = fetchProductById(product.id)
            if (fresh == null) {
                shopDao.insertProduct(product)
            }
        } catch (_: Exception) {
            shopDao.insertProduct(product)
        }
        true
    }

    suspend fun purchaseProduct(id: String, count: Int): Boolean {
        if (id.isBlank() || count < 1) return false
        return try {
            val serverOrder = orders.placeServerOrder(id, count)
            if (serverOrder == null) return false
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
                                reelsUri = "",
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
                                barcodeType = dto.barcodeType
                            ).resolved()
                            shopDao.insertProduct(entity)
                        }
                    }
                }
            } catch (_: Exception) {}
            true
        } catch (_: Exception) { false }
    }

    suspend fun fetchProductById(productId: String): com.example.data.database.ProductEntity? {
        if (productId.isBlank()) return null
        shopDao.getProductById(productId)?.let { return it }
        return try {
            val response = aiApiService.getProductById(productId)
            if (!response.isSuccessful) return null
            val dto = response.body() ?: return null
            if (dto.id.isBlank()) return null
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
                reelsUri = "",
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
                barcodeType = dto.barcodeType
            ).resolved()
            shopDao.insertProduct(entity)
            entity
        } catch (_: Exception) { null }
    }

    suspend fun deleteProduct(id: String) {
        val user = session.currentUserValue()

        val deletedOnServer = try {
            aiApiService.deleteProductOnServer(id).isSuccessful
        } catch (_: Exception) { false }
        if (!deletedOnServer) {

            return
        }
        shopDao.deleteProductById(id)
        if (user != null) {
            val updated = user.copy(productsCount = (user.productsCount - 1).coerceAtLeast(0))
            shopDao.insertMerchant(updated)
            session.setCurrentUser(updated)
        }
    }

    fun productPagingSource(query: String): androidx.paging.PagingSource<Int, com.example.data.database.ProductEntity> {
        val q = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return shopDao.pagingSearch(q)
    }

    suspend fun upsertNetworkProducts(dtos: List<com.example.data.ai.dto.ProductSyncDto>) = withContext(Dispatchers.IO) {
        if (dtos.isEmpty()) return@withContext
        try {
            val db = com.example.data.database.ShopDatabase.getDatabase(context)
            db.withTransaction {
                for (dto in dtos) {
                    if (dto.id.isBlank()) continue
                    shopDao.insertProduct(
                        com.example.data.database.ProductEntity(
                            id = dto.id, title = dto.title, description = dto.description,
                            price = dto.price, currency = dto.currency, category = dto.category,
                            quantity = dto.quantity, logoUri = dto.logoUri, imagesUris = dto.imagesUris,
                            reelsUri = "", merchantId = dto.merchantId, merchantName = dto.merchantName,
                            merchantPhone = dto.merchantPhone, likes = dto.likes, rating = dto.rating,
                            dateAdded = if (dto.dateAdded != 0L) dto.dateAdded else System.currentTimeMillis(),
                            latitude = dto.latitude, longitude = dto.longitude, address = dto.address,
                            commercialZone = dto.commercialZone, facebookLink = dto.facebookLink,
                            instagramLink = dto.instagramLink, whatsappNumber = dto.whatsappNumber,
                            barcodeValue = dto.barcodeValue, barcodeImageUri = dto.barcodeImageUri,
                            barcodeType = dto.barcodeType
                        ).resolved()
                    )
                }
            }
        } catch (_: Exception) {  }
    }

    suspend fun syncProductsFromServer(maxPages: Int = 20 ): Boolean = withContext(Dispatchers.IO) {
        try {

            val localIds = shopDao.getProductsSync(limit = 1000, offset = 0).map { it.id }.toSet().toMutableSet()

            var cursor: String? = null
            var pageCount = 0
            var hasMore = true
            while (hasMore && pageCount++ < maxPages) {
                val response = try {
                    aiApiService.getProducts(page = null, limit = 50, cursor = cursor)
                } catch (e: java.io.IOException) {
                    return@withContext false
                }
                if (!response.isSuccessful) {
                    if (response.code() == 404) break
                    return@withContext false
                }
                val serverProducts = response.body() ?: break
                if (serverProducts.isEmpty()) break
                val db = com.example.data.database.ShopDatabase.getDatabase(context)
                db.withTransaction {
                    val existingById = shopDao.getProductsByIds(serverProducts.map { it.id })
                        .associateBy { it.id }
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
                                    imagesUris = dto.imagesUris,
                                    reelsUri = "",
                                    merchantId = dto.merchantId,
                                    merchantName = dto.merchantName,
                                    merchantPhone = "",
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
                                    barcodeType = dto.barcodeType
                                ).resolved()
                            )
                            localIds.add(dto.id)
                        } else {
                            val existing = existingById[dto.id]
                            if (existing != null) {
                                shopDao.insertProduct(existing.copy(
                                    title = dto.title, description = dto.description, price = dto.price,
                                    category = dto.category, quantity = dto.quantity, logoUri = dto.logoUri,
                                    imagesUris = dto.imagesUris, likes = dto.likes, rating = dto.rating,
                                    latitude = dto.latitude, longitude = dto.longitude, address = dto.address,
                                    commercialZone = dto.commercialZone, facebookLink = dto.facebookLink,
                                    instagramLink = dto.instagramLink, whatsappNumber = dto.whatsappNumber,
                                    barcodeValue = dto.barcodeValue, barcodeImageUri = dto.barcodeImageUri,
                                    barcodeType = dto.barcodeType
                                ).resolved())
                            }
                        }
                    }
                }

                val (nextCursor, more) = parseCursorHeaders(response.headers())
                cursor = nextCursor
                hasMore = more && cursor != null && serverProducts.isNotEmpty()
                session.storeCursor("products", cursor)
                if (!hasMore) break
                kotlinx.coroutines.delay(50)
            }
            true
        } catch (e: java.io.IOException) { false }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
    }
}
