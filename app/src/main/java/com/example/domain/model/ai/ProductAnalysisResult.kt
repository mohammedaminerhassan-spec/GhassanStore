package com.example.domain.model.ai

import com.squareup.moshi.JsonClass

// ══════════════════════════════════════════════════════════
// AI PRODUCT ANALYSIS — Domain Model
// Represents the full AI analysis result for a product.
// ══════════════════════════════════════════════════════════

@JsonClass(generateAdapter = true)
data class ProductAnalysisResult(
    val productId: String,
    val timestamp: Long = System.currentTimeMillis(),

    // ── Image Analysis ─────────────────────────────────────
    val imageAnalysis: ImageAnalysis,

    // ── Text Analysis ──────────────────────────────────────
    val titleAnalysis: TextQualityAnalysis,
    val descriptionAnalysis: TextQualityAnalysis,
    val categoryAccuracy: Float,           // 0.0..1.0
    val priceRealism: PriceRealism,

    // ── Overall Scores ─────────────────────────────────────
    val overallScore: Float,               // 0.0..100.0
    val confidenceScore: Float,            // 0.0..1.0
    val completenessScore: Float,          // 0.0..1.0

    // ── Actionable Feedback ────────────────────────────────
    val suggestions: List<String>,
    val warnings: List<String>,
    val recommendedImprovements: List<Improvement>,

    // ── Ranking Impact ─────────────────────────────────────
    val estimatedRankingBoost: Float,     // how much this product benefits from AI boost
    val readyToPublish: Boolean
)

@JsonClass(generateAdapter = true)
data class ImageAnalysis(
    val score: Float,                    // 0.0..1.0
    val resolution: ImageResolution,
    val isBlurry: Boolean,
    val blurScore: Float,               // higher = more blur
    val lightingScore: Float,           // 0.0..1.0 (1.0 = perfect lighting)
    val backgroundScore: Float,         // 0.0..1.0 (1.0 = clean/white background)
    val productVisibilityScore: Float,  // 0.0..1.0 (is product clearly visible?)
    val angleScore: Float,              // 0.0..1.0 (good product angle?)
    val isCropped: Boolean,
    val appearsFake: Boolean,
    val fakeConfidence: Float,          // 0.0..1.0 (confidence that image is fake)
    val isDuplicate: Boolean,
    val issues: List<String>
)

@JsonClass(generateAdapter = true)
data class ImageResolution(
    val width: Int,
    val height: Int,
    val megapixels: Float,
    val quality: ResolutionQuality
)

enum class ResolutionQuality { VERY_LOW, LOW, ACCEPTABLE, GOOD, EXCELLENT }

@JsonClass(generateAdapter = true)
data class TextQualityAnalysis(
    val score: Float,              // 0.0..1.0
    val length: Int,
    val hasKeywords: Boolean,
    val keywordsFound: List<String>,
    val missingInfo: List<String>,
    val languageDetected: String,
    val readabilityScore: Float,   // 0.0..1.0
    val issues: List<String>
)

@JsonClass(generateAdapter = true)
data class PriceRealism(
    val isRealistic: Boolean,
    val estimatedMarketValue: Double,
    val priceGapPercent: Float,        // % difference from market value
    val currency: String,
    val assessment: PriceAssessment
)

enum class PriceAssessment { TOO_LOW, FAIR, SLIGHTLY_HIGH, TOO_HIGH, SUSPICIOUS }

@JsonClass(generateAdapter = true)
data class Improvement(
    val type: ImprovementType,
    val priority: ImprovementPriority,
    val description: String,
    val actionLabel: String
)

enum class ImprovementType {
    IMAGE_QUALITY, IMAGE_LIGHTING, IMAGE_BACKGROUND, IMAGE_RESOLUTION,
    TITLE_LENGTH, TITLE_KEYWORDS, DESCRIPTION_DETAIL, DESCRIPTION_KEYWORDS,
    CATEGORY_ACCURACY, PRICE_ADJUSTMENT, ADD_MORE_IMAGES, REMOVE_FAKE_IMAGE
}

enum class ImprovementPriority { CRITICAL, HIGH, MEDIUM, LOW }
