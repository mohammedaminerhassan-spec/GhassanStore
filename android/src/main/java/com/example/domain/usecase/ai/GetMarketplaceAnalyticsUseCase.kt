package com.example.domain.usecase.ai

import com.example.domain.model.ai.MarketplaceAnalyticsReport
import com.example.domain.model.ai.ReportType
import com.example.domain.repository.ai.IMarketplaceAnalyticsRepository
import javax.inject.Inject

class GetMarketplaceAnalyticsUseCase @Inject constructor(
    private val repository: IMarketplaceAnalyticsRepository
) {
    suspend operator fun invoke(type: ReportType = ReportType.WEEKLY): Result<MarketplaceAnalyticsReport> =
        repository.getAnalyticsReport(type)

    suspend fun recordView(productId: String, userId: String? = null) =
        repository.recordProductView(productId, userId)

    suspend fun recordClick(productId: String, userId: String? = null) =
        repository.recordProductClick(productId, userId)

    suspend fun recordSearch(query: String, resultsCount: Int) =
        repository.recordSearch(query, resultsCount)
}
