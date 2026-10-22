package com.example.data.ai.dto
import com.squareup.moshi.JsonClass
@JsonClass(generateAdapter = true)
data class ProductAnalysisRequestDto(
    val product_id: String,
    val title: String,
    val description: String,
    val category: String,
    val price: Double,
    val currency: String,
    val image_uris: List<String>,
    val merchant_id: String
)
@JsonClass(generateAdapter = true)
data class ProductAnalysisResponseDto(
    val product_id: String = "",
    val overall_score: Float = 0f,
    val confidence_score: Float = 0f,
    val completeness_score: Float = 0f,
    val image_score: Float = 0f,
    val title_score: Float = 0f,
    val description_score: Float = 0f,
    val category_accuracy: Float = 0f,
    val is_blurry: Boolean = false,
    val appears_fake: Boolean = false,
    val is_duplicate: Boolean = false,
    val price_is_realistic: Boolean = false,
    val estimated_market_value: Double = 0.0,
    val suggestions: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val improvements: List<ImprovementDto> = emptyList(),
    val ready_to_publish: Boolean = false,
    val timestamp: Long = 0L,
    val model: String = "unknown",
    val authoritative: Boolean = false,
    val image_analysis_available: Boolean = false,
    val market_estimate_available: Boolean = false
)
@JsonClass(generateAdapter = true)
data class ImprovementDto(
    val type: String = "",
    val priority: String = "",
    val description: String = "",
    val action_label: String = ""
)
@JsonClass(generateAdapter = true)
data class AnalyticsResponseDto(
    val report_type: String = "WEEKLY",
    val generated_at: Long = 0L,
    val total_products: Int = 0,
    val active_products: Int = 0,
    val inactive_products: Int = 0,
    val abandoned_products: Int = 0,
    val total_views: Long = 0L,
    val total_clicks: Long = 0L,
    val total_favorites: Long = 0L,
    val avg_ctr: Float = 0f,
    val conversion_rate: Float = 0f,
    val daily_growth_rate: Float = 0f,
    val weekly_growth_rate: Float = 0f,
    val monthly_growth_rate: Float = 0f,
    val best_categories: List<CategoryInsightDto> = emptyList(),
    val weak_categories: List<CategoryInsightDto> = emptyList(),
    val insights: List<MarketInsightDto> = emptyList(),
    val health_score: Float = 0f
)
@JsonClass(generateAdapter = true)
data class CategoryInsightDto(
    val name: String = "",
    val product_count: Int = 0,
    val total_views: Long = 0L,
    val conversion_rate: Float = 0f,
    val avg_product_score: Float = 0f,
    val trend: String = "stable"
)
@JsonClass(generateAdapter = true)
data class MarketInsightDto(
    val type: String = "INFO",
    val title: String = "",
    val description: String = "",
    val impact: String = "low",
    val action_required: Boolean = false
)
@JsonClass(generateAdapter = true)
data class TrackEventRequestDto(
    val event_type: String,
    val product_id: String?,
    val user_id: String?,
    val query: String?,
    val results_count: Int?,
    val timestamp: Long = System.currentTimeMillis(),
    val session_id: String
)
