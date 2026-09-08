package com.example.domain.model.ai

import com.squareup.moshi.JsonClass

// ══════════════════════════════════════════════════════════
// RECOMMENDATION — Domain Model
// Product recommendation engine models.
// Supports 6 recommendation surfaces.
// ══════════════════════════════════════════════════════════

@JsonClass(generateAdapter = true)
data class RecommendationFeed(
    val userId: String,
    val generatedAt: Long = System.currentTimeMillis(),
    val sections: List<RecommendationSection>
)

@JsonClass(generateAdapter = true)
data class RecommendationSection(
    val type: RecommendationType,
    val title: String,                    // localized title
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
    val confidenceScore: Float,          // 0.0..1.0 how confident AI is
    val reasonCode: ReasonCode,          // why this was recommended
    val reasonLabel: String              // human-readable reason
)

enum class RecommendationType {
    CUSTOMERS_ALSO_VIEWED,     // collaborative filtering
    SIMILAR_PRODUCTS,          // content-based (same category/features)
    RECOMMENDED_FOR_YOU,       // hybrid (user interests + history)
    RECENTLY_VIEWED,           // session-based
    TRENDING,                  // platform-wide trending
    POPULAR_NEAR_YOU,          // geo-based (city/region)
    BECAUSE_YOU_SEARCHED,      // query-based
    CONTINUE_SHOPPING          // incomplete purchase flow
}

enum class RecommendationAlgorithm {
    COLLABORATIVE_FILTERING,   // user-to-user similarity
    CONTENT_BASED,             // product feature similarity
    HYBRID,                    // mix of CF + CB
    SESSION_BASED,             // within current session
    POPULARITY,                // simple popularity score
    TRENDING_DETECTION,        // velocity-based trending
    GEO_PROXIMITY              // location-aware
}

enum class ReasonCode {
    SAME_CATEGORY, SAME_SELLER, PRICE_RANGE, FREQUENTLY_BOUGHT_TOGETHER,
    USER_VIEWED_SIMILAR, USER_SEARCHED_RELATED, TRENDING_IN_CATEGORY,
    POPULAR_IN_REGION, HIGH_RATED, RECENTLY_ADDED, ON_DISCOUNT
}

// ── Collaborative Filtering User Profile ─────────────────

data class UserInterestProfile(
    val userId: String,
    val viewedCategories: Map<String, Int>,     // category -> view count
    val searchedTerms: List<String>,
    val favoritedProductIds: List<String>,
    val viewedProductIds: List<String>,         // last 100 products viewed
    val sessionProductIds: List<String>,        // current session
    val priceRange: ClosedFloatingPointRange<Double>?,
    val preferredCurrencies: List<String>
)

// ── Content-Based Similarity ──────────────────────────────

data class ProductFeatureVector(
    val productId: String,
    val category: String,
    val priceNormalized: Float,
    val titleEmbedding: List<Float>,             // 128-dim or similar
    val descriptionEmbedding: List<Float>,
    val imageColorHistogram: List<Float>?        // optional color features
) {
    /** Cosine similarity between two product vectors */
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
