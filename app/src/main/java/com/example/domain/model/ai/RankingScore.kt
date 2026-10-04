package com.example.domain.model.ai

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class RankingScore(
    val productId: String,
    val computedAt: Long = System.currentTimeMillis(),

    val imageQualityScore: Float,
    val titleQualityScore: Float,
    val descriptionQualityScore: Float,
    val ctrScore: Float,
    val favoritesScore: Float,
    val sharesScore: Float,
    val viewsScore: Float,
    val engagementScore: Float,
    val conversionRateScore: Float,
    val freshnessScore: Float,
    val sellerReputationScore: Float,
    val userAffinityScore: Float,
    val categoryPopularityScore: Float,
    val spamScore: Float,
    val reportCountPenalty: Float,
    val negativeFeedbackPenalty: Float,

    val finalScore: Float,

    val isPromoted: Boolean = false,
    val promotionBoost: Float = 0f,
    val isFlagged: Boolean = false,
    val flagReason: String? = null
) {
    companion object {

        const val W_IMAGE_QUALITY = 0.12f
        const val W_TITLE_QUALITY = 0.08f
        const val W_DESC_QUALITY = 0.05f
        const val W_CTR = 0.18f
        const val W_FAVORITES = 0.06f
        const val W_SHARES = 0.04f
        const val W_VIEWS = 0.05f
        const val W_ENGAGEMENT = 0.10f
        const val W_CONVERSION = 0.10f
        const val W_FRESHNESS = 0.08f
        const val W_SELLER_REP = 0.07f
        const val W_USER_AFFINITY = 0.07f

        fun compute(
            imageQuality: Float,
            titleQuality: Float,
            descQuality: Float,
            ctr: Float,
            favorites: Float,
            shares: Float,
            views: Float,
            engagement: Float,
            conversion: Float,
            freshness: Float,
            sellerRep: Float,
            userAffinity: Float,
            categoryPopularity: Float,
            spamPenalty: Float = 0f,
            reportPenalty: Float = 0f,
            negativePenalty: Float = 0f,
            isPromoted: Boolean = false,
            promotionBoost: Float = 0f
        ): Float {
            val rawScore = (imageQuality * W_IMAGE_QUALITY) +
                    (titleQuality * W_TITLE_QUALITY) +
                    (descQuality * W_DESC_QUALITY) +
                    (ctr * W_CTR) +
                    (favorites * W_FAVORITES) +
                    (shares * W_SHARES) +
                    (views * W_VIEWS) +
                    (engagement * W_ENGAGEMENT) +
                    (conversion * W_CONVERSION) +
                    (freshness * W_FRESHNESS) +
                    (sellerRep * W_SELLER_REP) +
                    (userAffinity * W_USER_AFFINITY)

            val penalizedScore = rawScore - spamPenalty - reportPenalty - negativePenalty

            val boostedScore = if (isPromoted) {
                penalizedScore + (promotionBoost.coerceIn(0f, 0.2f))
            } else {
                penalizedScore
            }

            return (boostedScore * 100f).coerceIn(0f, 100f)
        }

        fun computeFreshness(dateAddedMs: Long, halfLifeDays: Float = 7f): Float {
            val ageMs = System.currentTimeMillis() - dateAddedMs
            val ageDays = ageMs / (1000 * 60 * 60 * 24f)
            val decayConstant = 0.693f / halfLifeDays
            return kotlin.math.exp(-decayConstant * ageDays).coerceIn(0f, 1f)
        }

        fun normalizeCount(count: Int, maxExpected: Int = 10_000): Float {
            if (count <= 0) return 0f
            return (kotlin.math.ln(count.toDouble() + 1) /
                    kotlin.math.ln(maxExpected.toDouble() + 1)).toFloat().coerceIn(0f, 1f)
        }
    }
}

@JsonClass(generateAdapter = true)
data class RankedProduct(
    val productId: String,
    val rankPosition: Int,
    val score: RankingScore,
    val feedSection: FeedSection
)

enum class FeedSection {
    MAIN_FEED, TRENDING, FOR_YOU, NEARBY, NEW_ARRIVALS, PREMIUM
}
