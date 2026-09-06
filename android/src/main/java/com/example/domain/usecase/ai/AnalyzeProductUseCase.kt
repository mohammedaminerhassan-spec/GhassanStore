package com.example.domain.usecase.ai

import com.example.data.database.ProductEntity
import com.example.domain.model.ai.ProductAnalysisResult
import com.example.domain.repository.ai.IAiProductAnalysisRepository
import javax.inject.Inject

// ══════════════════════════════════════════════════════════
// ANALYZE PRODUCT USE CASE
// Single-responsibility use case for product AI analysis.
// ══════════════════════════════════════════════════════════

class AnalyzeProductUseCase @Inject constructor(
    private val repository: IAiProductAnalysisRepository
) {
    /**
     * Execute full AI analysis on a product.
     * - Checks local cache first
     * - Falls back to remote AI if cache is stale or missing
     * @return Result wrapping the full ProductAnalysisResult
     */
    suspend operator fun invoke(product: ProductEntity): Result<ProductAnalysisResult> {
        // Check cache first
        val cached = repository.getCachedAnalysis(product.id)
        if (cached != null) {
            return Result.success(cached)
        }
        return repository.analyzeProduct(product)
    }

    /** Force a fresh analysis, bypassing cache */
    suspend fun forceFresh(product: ProductEntity): Result<ProductAnalysisResult> {
        repository.invalidateCache(product.id)
        return repository.analyzeProduct(product)
    }

    /** Get just the score quickly (no full analysis) */
    suspend fun getScore(productId: String): Float? {
        return repository.getProductScore(productId)
    }
}
