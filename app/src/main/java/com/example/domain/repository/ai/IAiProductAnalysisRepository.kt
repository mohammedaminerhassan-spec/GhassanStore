package com.example.domain.repository.ai

import com.example.data.database.ProductEntity
import com.example.domain.model.ai.ProductAnalysisResult
import kotlinx.coroutines.flow.Flow

// ══════════════════════════════════════════════════════════
// AI PRODUCT ANALYSIS REPOSITORY INTERFACE
// Fully decoupled from implementation (Clean Architecture).
// Supports: Gemini Vision, Groq, OpenAI, Local models.
// ══════════════════════════════════════════════════════════

interface IAiProductAnalysisRepository {

    /**
     * Analyze a single product and return a comprehensive AI analysis result.
     * Uses Vision AI for image analysis and NLP for text analysis.
     * Results are cached locally to avoid redundant API calls.
     */
    suspend fun analyzeProduct(product: ProductEntity): Result<ProductAnalysisResult>

    /**
     * Get cached analysis for a product (if available and not stale).
     * Returns null if no cached result or if cache is expired.
     */
    suspend fun getCachedAnalysis(productId: String): ProductAnalysisResult?

    /**
     * Batch analyze all products for a merchant (runs in background).
     * Emits progress as Flow<ProductAnalysisResult>.
     */
    fun analyzeMerchantProducts(merchantId: String): Flow<ProductAnalysisResult>

    /**
     * Invalidate cached analysis for a product (call after product update).
     */
    suspend fun invalidateCache(productId: String)

    /**
     * Get the overall analysis score for a product (quick lookup).
     * Returns null if product has not been analyzed yet.
     */
    suspend fun getProductScore(productId: String): Float?

    /**
     * Subscribe to analysis results for all products in real-time.
     */
    fun observeAllAnalysisResults(): Flow<List<ProductAnalysisResult>>
}
