package com.example.domain.model.ai

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class MarketplaceAnalyticsReport(
    val generatedAt: Long = System.currentTimeMillis(),
    val reportType: ReportType,

    val totalProducts: Int,
    val activeProducts: Int,
    val inactiveProducts: Int,
    val abandonedProducts: Int,
    val newProductsToday: Int,
    val newProductsThisWeek: Int,
    val newProductsThisMonth: Int,

    val bestCategories: List<CategoryInsight>,
    val weakCategories: List<CategoryInsight>,
    val trendingCategories: List<String>,

    val totalSellers: Int,
    val activeSellers: Int,
    val topSellers: List<SellerPerformance>,
    val lowPerformanceSellers: List<SellerPerformance>,

    val totalViews: Long,
    val totalClicks: Long,
    val totalFavorites: Long,
    val totalShares: Long,
    val averageCtr: Float,
    val conversionRate: Float,

    val dailyGrowthRate: Float,
    val weeklyGrowthRate: Float,
    val monthlyGrowthRate: Float,

    val insights: List<MarketInsight>,
    val recommendations: List<String>,
    val healthScore: Float
)

enum class ReportType { DAILY, WEEKLY, MONTHLY, CUSTOM }

@JsonClass(generateAdapter = true)
data class CategoryInsight(
    val categoryName: String,
    val productCount: Int,
    val totalViews: Long,
    val conversionRate: Float,
    val avgProductScore: Float,
    val trend: Trend
)

@JsonClass(generateAdapter = true)
data class SellerPerformance(
    val merchantId: String,
    val merchantName: String,
    val productCount: Int,
    val avgProductScore: Float,
    val totalViews: Long,
    val conversionRate: Float,
    val performanceIndex: Float,
    val tier: SellerTier
)

enum class SellerTier { BRONZE, SILVER, GOLD, PLATINUM, ELITE }
enum class Trend { RISING, STABLE, DECLINING, NEW }

@JsonClass(generateAdapter = true)
data class MarketInsight(
    val type: InsightType,
    val title: String,
    val description: String,
    val impact: InsightImpact,
    val actionRequired: Boolean
)

enum class InsightType {
    CATEGORY_OPPORTUNITY, PRICE_ANOMALY, QUALITY_DROP, TRAFFIC_SPIKE,
    SELLER_GROWTH, SPAM_DETECTED, DUPLICATE_CONTENT, TRENDING_KEYWORD
}
enum class InsightImpact { CRITICAL, HIGH, MEDIUM, LOW, INFORMATIONAL }
