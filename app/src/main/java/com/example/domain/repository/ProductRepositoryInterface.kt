package com.example.domain.repository

import com.example.core.domain.Result
import com.example.data.database.ProductEntity
import kotlinx.coroutines.flow.Flow

interface ProductRepositoryInterface {
    fun getAllProducts(): Flow<List<ProductEntity>>
    fun getProductsByMerchant(merchantId: String): Flow<List<ProductEntity>>
    suspend fun addProduct(
        title: String,
        description: String,
        category: String,
        quantity: Int,
        price: Double,
        currency: String,
        logoUri: String,
        imagesUris: String,
        reelsUri: String,
        merchantPhone: String?
    ): Result<Unit>
    suspend fun updateProduct(product: ProductEntity): Result<Unit>
    suspend fun deleteProduct(id: String): Result<Unit>
    suspend fun purchaseProduct(id: String, count: Int): Result<Boolean>
    suspend fun toggleFavorite(productId: String)
    fun isFavorite(productId: String): Boolean
    fun getFavoriteProductIds(): Flow<Set<String>>
}
