package com.example.domain.model.ai

import com.squareup.moshi.JsonClass

// ══════════════════════════════════════════════════════════
// RANKING SCORE — Domain Model
// Multi-signal product ranking score for the AI feed algorithm.
// Mimics TikTok/Instagram/Amazon ranking approach.
// ══════════════════════════════════════════════════════════

@JsonClass(generateAdapter = true)
data class RankingScore(
    val productId: String,
    val computedAt: Long = System.currentTimeMillis(),

    // ── Input Signals (0.0..1.0 each) ─────────────────────
    val imageQualityScore: Float,         // from Vision AI
    val titleQualityScore: Float,         // from NLP
    val descriptionQualityScore: Float,   // from NLP
    val ctrScore: Float,                  // click-through rate signal
    val favoritesScore: Float,            // normalized favorite count
    val sharesScore: Float,               // normalized share count
    val viewsScore: Float,                // normalized view count
    val engagementScore: Float,           // composite: likes+comments+shares
    val conversionRateScore: Float,       // product purchases / views
    val freshnessScore: Float,            // recency decay (newer = higher)
    val sellerReputationScore: Float,     // seller tier & history
    val userAffinityScore: Float,         // personalization signal
    val categoryPopularityScore: Float,   // category demand right now
    val spamScore: Float,                 // inverse: high spam = low score
    val reportCountPenalty: Float,        // penalty for reported products
    val negativeFeedbackPenalty: Float,   // penalty for bad reviews

    // ── Composite Score ────────────────────────────────────
    val finalScore: Float,               // weighted sum of all signals

    // ── Meta ───────────────────────────────────────────────
    val isPromoted: Boolean = false,
    val promotionBoost: Float = 0f,
    val isFlagged: Boolean = false,
    val flagReason: String? = null
) {
    companion object {
        // ── Weights (must sum to 1.0) ──────────────────────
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

        /**
         * Compute the final ranking score from all input signals.
         */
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

            // Apply penalties
            val penalizedScore = rawScore - spamPenalty - reportPenalty - negativePenalty

            // Apply promotion boost (capped at 20%)
            val boostedScore = if (isPromoted) {
                penalizedScore + (promotionBoost.coerceIn(0f, 0.2f))
            } else {
                penalizedScore
            }

            // Scale to 0..100 and clamp
            return (boostedScore * 100f).coerceIn(0f, 100f)
        }

        /**
         * Compute freshness decay score (1.0 = just added, decays over time).
         * Uses exponential decay with half-life of 7 days.
         */
        fun computeFreshness(dateAddedMs: Long, halfLifeDays: Float = 7f): Float {
            val ageMs = System.currentTimeMillis() - dateAddedMs
            val ageDays = ageMs / (1000 * 60 * 60 * 24f)
            val decayConstant = 0.693f / halfLifeDays  // ln(2) / half-life
            return kotlin.math.exp(-decayConstant * ageDays).coerceIn(0f, 1f)
        }

        /**
         * Normalize a raw count to 0..1 using logarithmic scaling.
         */
        fun normalizeCount(count: Int, maxExpected: Int = 10_000): Float {
            if (count <= 0) return 0f
            return (kotlin.math.ln(count.toDouble() + 1) /
                    kotlin.math.ln(maxExpected.toDouble() + 1)).toFloat().coerceIn(0f, 1f)
        }
    }
}

/** Ranked product entry in the AI-ranked feed */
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
