package com.example.domain.repository.ai

import com.example.data.database.ProductEntity
import com.example.domain.model.ai.ProductAnalysisResult
import kotlinx.coroutines.flow.Flow

interface IAiProductAnalysisRepository {

    suspend fun analyzeProduct(product: ProductEntity): Result<ProductAnalysisResult>

    suspend fun getCachedAnalysis(productId: String): ProductAnalysisResult?

    fun analyzeMerchantProducts(merchantId: String): Flow<ProductAnalysisResult>

    suspend fun invalidateCache(productId: String)

    suspend fun getProductScore(productId: String): Float?

    fun observeAllAnalysisResults(): Flow<List<ProductAnalysisResult>>
}
