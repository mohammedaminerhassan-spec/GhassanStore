package com.example.domain.model.ai
import com.squareup.moshi.JsonClass
@JsonClass(generateAdapter = true)
data class ProductAnalysisResult(
    val productId: String,
    val timestamp: Long = System.currentTimeMillis(),
    val imageAnalysis: ImageAnalysis,
    val titleAnalysis: TextQualityAnalysis,
    val descriptionAnalysis: TextQualityAnalysis,
    val categoryAccuracy: Float,
    val priceRealism: PriceRealism,
    val overallScore: Float,
    val confidenceScore: Float,
    val completenessScore: Float,
    val suggestions: List<String>,
    val warnings: List<String>,
    val recommendedImprovements: List<Improvement>,
    val estimatedRankingBoost: Float,
    val readyToPublish: Boolean,
    val analysisSource: String = "local-heuristic",
    val imageAnalysisAvailable: Boolean = false
)
@JsonClass(generateAdapter = true)
data class ImageAnalysis(
    val score: Float,
    val resolution: ImageResolution,
    val isBlurry: Boolean,
    val blurScore: Float,
    val lightingScore: Float,
    val backgroundScore: Float,
    val productVisibilityScore: Float,
    val angleScore: Float,
    val isCropped: Boolean,
    val appearsFake: Boolean,
    val fakeConfidence: Float,
    val isDuplicate: Boolean,
    val issues: List<String>,
    val visionAvailable: Boolean = false
)
@JsonClass(generateAdapter = true)
data class ImageResolution(
    val width: Int,
    val height: Int,
    val megapixels: Float,
    val quality: ResolutionQuality
)
enum class ResolutionQuality { VERY_LOW, LOW, ACCEPTABLE, GOOD, EXCELLENT, UNKNOWN }
@JsonClass(generateAdapter = true)
data class TextQualityAnalysis(
    val score: Float,
    val length: Int,
    val hasKeywords: Boolean,
    val keywordsFound: List<String>,
    val missingInfo: List<String>,
    val languageDetected: String,
    val readabilityScore: Float,
    val issues: List<String>
)
@JsonClass(generateAdapter = true)
data class PriceRealism(
    val isRealistic: Boolean,
    val estimatedMarketValue: Double,
    val priceGapPercent: Float,
    val currency: String,
    val assessment: PriceAssessment,
    val marketEstimateAvailable: Boolean = false
)
enum class PriceAssessment { TOO_LOW, FAIR, SLIGHTLY_HIGH, TOO_HIGH, SUSPICIOUS, UNKNOWN }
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
