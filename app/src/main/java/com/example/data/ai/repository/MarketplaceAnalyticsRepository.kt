package com.example.data.ai.repository
import com.example.data.ai.local.AiCacheDao
import com.example.data.ai.remote.AiApiService
import com.example.domain.model.ai.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
class MarketplaceAnalyticsRepositoryImpl @Inject constructor(
    private val cacheDao: AiCacheDao,
    private val aiApiService: AiApiService
) : com.example.domain.repository.ai.IMarketplaceAnalyticsRepository {
    private val _report = MutableStateFlow<com.example.domain.model.ai.MarketplaceAnalyticsReport?>(null)
    private val sessionId: String = java.util.UUID.randomUUID().toString()
    override suspend fun getAnalyticsReport(type: ReportType): Result<com.example.domain.model.ai.MarketplaceAnalyticsReport> {
        return try {
            val response = aiApiService.getAnalyticsReport(type.name)
            if (response.isSuccessful) {
                val dto = response.body() ?: return Result.success(generateOfflineReport(type))
                val report = mapDto(dto, type)
                _report.value = report
                Result.success(report)
            } else if (response.code() == 401 || response.code() == 429 || response.code() >= 500) {
                // No fake success on auth/rate-limit/server errors; the
                // all-zero offline report (healthScore was a fabricated 50)
                // masked outages as plausible analytics. True offline
                // (exception, no HTTP response) still uses it below.
                Result.failure(Exception("analytics_http_${response.code()}"))
            } else {
                Result.success(generateOfflineReport(type))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.success(generateOfflineReport(type))
        }
    }
    override fun observeAnalytics() = _report.asStateFlow()
    override suspend fun recordProductView(productId: String, userId: String?) {
        try { aiApiService.trackEvent(com.example.data.ai.dto.TrackEventRequestDto(
            event_type = "view", product_id = productId, user_id = userId,
            query = null, results_count = null, session_id = sessionId
        )) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
    }
    override suspend fun recordProductClick(productId: String, userId: String?) {
        try { aiApiService.trackEvent(com.example.data.ai.dto.TrackEventRequestDto(
            event_type = "click", product_id = productId, user_id = userId,
            query = null, results_count = null, session_id = sessionId
        )) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
    }
    override suspend fun recordSearch(query: String, resultsCount: Int) {
        try { aiApiService.trackEvent(com.example.data.ai.dto.TrackEventRequestDto(
            event_type = "search", product_id = null, user_id = null,
            query = query, results_count = resultsCount, session_id = sessionId
        )) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
    }
    override suspend fun recordFavorite(productId: String, userId: String?) {
        try { aiApiService.trackEvent(com.example.data.ai.dto.TrackEventRequestDto(
            event_type = "favorite", product_id = productId, user_id = userId,
            query = null, results_count = null, session_id = sessionId
        )) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
    }
    override suspend fun invalidateCache() { cacheDao.deleteByType(com.example.data.ai.local.AiCacheType.ANALYTICS_REPORT) }
    private fun mapDto(dto: com.example.data.ai.dto.AnalyticsResponseDto, type: ReportType) =
        com.example.domain.model.ai.MarketplaceAnalyticsReport(
            reportType = type,
            totalProducts = dto.total_products,
            activeProducts = dto.active_products,
            inactiveProducts = dto.inactive_products,
            abandonedProducts = dto.abandoned_products,
            newProductsToday = 0, newProductsThisWeek = 0, newProductsThisMonth = 0,
            bestCategories = dto.best_categories.map { c ->
                com.example.domain.model.ai.CategoryInsight(c.name, c.product_count, c.total_views, c.conversion_rate, c.avg_product_score, Trend.RISING)
            },
            weakCategories = dto.weak_categories.map { c ->
                com.example.domain.model.ai.CategoryInsight(c.name, c.product_count, c.total_views, c.conversion_rate, c.avg_product_score, Trend.DECLINING)
            },
            trendingCategories = dto.best_categories.take(3).map { it.name },
            totalSellers = 0, activeSellers = 0,
            topSellers = emptyList(), lowPerformanceSellers = emptyList(),
            totalViews = dto.total_views, totalClicks = dto.total_clicks,
            totalFavorites = dto.total_favorites, totalShares = 0L,
            averageCtr = dto.avg_ctr, conversionRate = dto.conversion_rate,
            dailyGrowthRate = dto.daily_growth_rate,
            weeklyGrowthRate = dto.weekly_growth_rate,
            monthlyGrowthRate = dto.monthly_growth_rate,
            insights = dto.insights.map { i ->
                com.example.domain.model.ai.MarketInsight(InsightType.CATEGORY_OPPORTUNITY, i.title, i.description, InsightImpact.MEDIUM, i.action_required)
            },
            recommendations = emptyList(),
            healthScore = dto.health_score
        )
    private fun generateOfflineReport(type: ReportType) = com.example.domain.model.ai.MarketplaceAnalyticsReport(
        reportType = type, totalProducts = 0, activeProducts = 0, inactiveProducts = 0,
        abandonedProducts = 0, newProductsToday = 0, newProductsThisWeek = 0, newProductsThisMonth = 0,
        bestCategories = emptyList(), weakCategories = emptyList(), trendingCategories = emptyList(),
        totalSellers = 0, activeSellers = 0, topSellers = emptyList(), lowPerformanceSellers = emptyList(),
        totalViews = 0L, totalClicks = 0L, totalFavorites = 0L, totalShares = 0L,
        averageCtr = 0f, conversionRate = 0f, dailyGrowthRate = 0f,
        weeklyGrowthRate = 0f, monthlyGrowthRate = 0f,
        insights = emptyList(), recommendations = listOf("تحقق من اتصال الإنترنت لعرض التحليلات"),
        healthScore = 0f
    )
}
