package com.example.domain.repository.ai

import com.example.domain.model.ai.MarketplaceAnalyticsReport
import com.example.domain.model.ai.ReportType
import kotlinx.coroutines.flow.Flow

interface IMarketplaceAnalyticsRepository {
    suspend fun getAnalyticsReport(type: ReportType): Result<MarketplaceAnalyticsReport>
    fun observeAnalytics(): Flow<MarketplaceAnalyticsReport?>
    suspend fun recordProductView(productId: String, userId: String?)
    suspend fun recordProductClick(productId: String, userId: String?)
    suspend fun recordSearch(query: String, resultsCount: Int)
    suspend fun recordFavorite(productId: String, userId: String?)
    suspend fun invalidateCache()
}
