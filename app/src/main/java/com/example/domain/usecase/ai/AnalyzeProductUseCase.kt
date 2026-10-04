package com.example.domain.usecase.ai

import com.example.data.database.ProductEntity
import com.example.domain.model.ai.ProductAnalysisResult
import com.example.domain.repository.ai.IAiProductAnalysisRepository
import javax.inject.Inject

class AnalyzeProductUseCase @Inject constructor(
    private val repository: IAiProductAnalysisRepository
) {

    suspend operator fun invoke(product: ProductEntity): Result<ProductAnalysisResult> {

        val cached = repository.getCachedAnalysis(product.id)
        if (cached != null) {
            return Result.success(cached)
        }
        return repository.analyzeProduct(product)
    }

    suspend fun forceFresh(product: ProductEntity): Result<ProductAnalysisResult> {
        repository.invalidateCache(product.id)
        return repository.analyzeProduct(product)
    }

    suspend fun getScore(productId: String): Float? {
        return repository.getProductScore(productId)
    }
}
