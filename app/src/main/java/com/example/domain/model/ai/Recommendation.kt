package com.example.domain.model.ai

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class RecommendationFeed(
    val userId: String,
    val generatedAt: Long = System.currentTimeMillis(),
    val sections: List<RecommendationSection>
)

@JsonClass(generateAdapter = true)
data class RecommendationSection(
    val type: RecommendationType,
    val title: String,
    val subtitle: String?,
    val items: List<RecommendedProduct>,
    val algorithm: RecommendationAlgorithm
)

@JsonClass(generateAdapter = true)
data class RecommendedProduct(
    val productId: String,
    val title: String,
    val price: Double,
    val currency: String,
    val logoUri: String,
    val merchantName: String,
    val category: String,
    val confidenceScore: Float,
    val reasonCode: ReasonCode,
    val reasonLabel: String
)

enum class RecommendationType {
    CUSTOMERS_ALSO_VIEWED,
    SIMILAR_PRODUCTS,
    RECOMMENDED_FOR_YOU,
    RECENTLY_VIEWED,
    TRENDING,
    POPULAR_NEAR_YOU,
    BECAUSE_YOU_SEARCHED,
    CONTINUE_SHOPPING
}

enum class RecommendationAlgorithm {
    COLLABORATIVE_FILTERING,
    CONTENT_BASED,
    HYBRID,
    SESSION_BASED,
    POPULARITY,
    TRENDING_DETECTION,
    GEO_PROXIMITY
}

enum class ReasonCode {
    SAME_CATEGORY, SAME_SELLER, PRICE_RANGE, FREQUENTLY_BOUGHT_TOGETHER,
    USER_VIEWED_SIMILAR, USER_SEARCHED_RELATED, TRENDING_IN_CATEGORY,
    POPULAR_IN_REGION, HIGH_RATED, RECENTLY_ADDED, ON_DISCOUNT
}

data class UserInterestProfile(
    val userId: String,
    val viewedCategories: Map<String, Int>,
    val searchedTerms: List<String>,
    val favoritedProductIds: List<String>,
    val viewedProductIds: List<String>,
    val sessionProductIds: List<String>,
    val priceRange: ClosedFloatingPointRange<Double>?,
    val preferredCurrencies: List<String>
)

data class ProductFeatureVector(
    val productId: String,
    val category: String,
    val priceNormalized: Float,
    val titleEmbedding: List<Float>,
    val descriptionEmbedding: List<Float>,
    val imageColorHistogram: List<Float>?
) {

    fun similarityTo(other: ProductFeatureVector): Float {
        val a = titleEmbedding
        val b = other.titleEmbedding
        if (a.size != b.size || a.isEmpty()) return 0f
        val dot = a.zip(b).sumOf { (x, y) -> (x * y).toDouble() }
        val magA = kotlin.math.sqrt(a.sumOf { (it * it).toDouble() })
        val magB = kotlin.math.sqrt(b.sumOf { (it * it).toDouble() })
        if (magA == 0.0 || magB == 0.0) return 0f
        return (dot / (magA * magB)).toFloat().coerceIn(-1f, 1f)
    }
}
