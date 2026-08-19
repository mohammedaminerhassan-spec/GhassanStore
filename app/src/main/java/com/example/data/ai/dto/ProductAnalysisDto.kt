package com.example.data.ai.dto

import com.squareup.moshi.JsonClass

// ══════════════════════════════════════════════════════════
// AI DTOs — Data Transfer Objects
// Used for serializing/deserializing AI API responses.
// ══════════════════════════════════════════════════════════

// ── Product Analysis DTO ──────────────────────────────────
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
    val product_id: String,
    val overall_score: Float,
    val confidence_score: Float,
    val completeness_score: Float,
    val image_score: Float,
    val title_score: Float,
    val description_score: Float,
    val category_accuracy: Float,
    val is_blurry: Boolean,
    val appears_fake: Boolean,
    val is_duplicate: Boolean,
    val price_is_realistic: Boolean,
    val estimated_market_value: Double,
    val suggestions: List<String>,
    val warnings: List<String>,
    val improvements: List<ImprovementDto>,
    val ready_to_publish: Boolean,
    val timestamp: Long
)

@JsonClass(generateAdapter = true)
data class ImprovementDto(
    val type: String,
    val priority: String,
    val description: String,
    val action_label: String
)

// ── Analytics DTO ─────────────────────────────────────────
@JsonClass(generateAdapter = true)
data class AnalyticsResponseDto(
    val report_type: String,
    val generated_at: Long,
    val total_products: Int,
    val active_products: Int,
    val inactive_products: Int,
    val abandoned_products: Int,
    val total_views: Long,
    val total_clicks: Long,
    val total_favorites: Long,
    val avg_ctr: Float,
    val conversion_rate: Float,
    val daily_growth_rate: Float,
    val weekly_growth_rate: Float,
    val monthly_growth_rate: Float,
    val best_categories: List<CategoryInsightDto>,
    val weak_categories: List<CategoryInsightDto>,
    val insights: List<MarketInsightDto>,
    val health_score: Float
)

@JsonClass(generateAdapter = true)
data class CategoryInsightDto(
    val name: String,
    val product_count: Int,
    val total_views: Long,
    val conversion_rate: Float,
    val avg_product_score: Float,
    val trend: String
)

@JsonClass(generateAdapter = true)
data class MarketInsightDto(
    val type: String,
    val title: String,
    val description: String,
    val impact: String,
    val action_required: Boolean
)

// ── Event Tracking DTO ────────────────────────────────────
@JsonClass(generateAdapter = true)
data class TrackEventRequestDto(
    val event_type: String,       // "view", "click", "favorite", "search", "purchase"
    val product_id: String?,
    val user_id: String?,
    val query: String?,
    val results_count: Int?,
    val timestamp: Long = System.currentTimeMillis(),
    val session_id: String
)
