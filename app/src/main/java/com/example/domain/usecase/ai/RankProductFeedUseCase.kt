package com.example.domain.usecase.ai

import com.example.data.database.ProductEntity
import com.example.domain.model.ai.FeedSection
import com.example.domain.model.ai.RankedProduct
import com.example.domain.model.ai.RankingScore
import com.example.domain.model.ai.UserInterestProfile
import com.example.domain.repository.ai.ISearchRankingRepository
import com.example.domain.repository.ai.RankingSignalUpdate
import com.example.domain.repository.ai.SignalType
import javax.inject.Inject

class RankProductFeedUseCase @Inject constructor(
    private val repository: ISearchRankingRepository
) {

    suspend operator fun invoke(
        products: List<ProductEntity>,
        userProfile: UserInterestProfile? = null,
        section: FeedSection = FeedSection.MAIN_FEED,
        page: Int = 0,
        pageSize: Int = 20
    ): Result<List<RankedProduct>> {
        return if (products.isEmpty()) {
            Result.success(emptyList())
        } else {
            repository.getRankedFeed(products, userProfile, section, page, pageSize)
                .recoverWith { localRankFallback(products, page, pageSize, section) }
        }
    }

    suspend fun recordSignal(productId: String, signal: SignalType, userId: String? = null) {
        repository.updateRankingSignal(
            productId,
            RankingSignalUpdate(productId, signal, 1f, userId)
        )
    }

    private fun localRankFallback(
        products: List<ProductEntity>,
        page: Int,
        pageSize: Int,
        section: FeedSection
    ): Result<List<RankedProduct>> {
        val ranked = products
            .sortedByDescending { product ->
                val freshness = RankingScore.computeFreshness(product.dateAdded)
                val likesNorm = RankingScore.normalizeCount(product.likes)

                (freshness * 0.6f) + (likesNorm * 0.4f)
            }
            .drop(page * pageSize)
            .take(pageSize)
            .mapIndexed { index, product ->
                val freshness = RankingScore.computeFreshness(product.dateAdded)
                val likesNorm = RankingScore.normalizeCount(product.likes)
                val finalScore = ((freshness * 0.6f + likesNorm * 0.4f) * 100f).coerceIn(0f, 100f)
                RankedProduct(
                    productId = product.id,
                    rankPosition = page * pageSize + index + 1,
                    score = RankingScore(
                        productId = product.id,
                        imageQualityScore = 0.5f,
                        titleQualityScore = 0.5f,
                        descriptionQualityScore = 0.5f,
                        ctrScore = 0f,
                        favoritesScore = likesNorm,
                        sharesScore = 0f,
                        viewsScore = 0f,
                        engagementScore = likesNorm,
                        conversionRateScore = 0f,
                        freshnessScore = freshness,
                        sellerReputationScore = 0.5f,
                        userAffinityScore = 0f,
                        categoryPopularityScore = 0.5f,
                        spamScore = 0f,
                        reportCountPenalty = 0f,
                        negativeFeedbackPenalty = 0f,
                        finalScore = finalScore
                    ),
                    feedSection = section
                )
            }
        return Result.success(ranked)
    }
}

private fun <T> Result<T>.recoverWith(fallback: () -> Result<T>): Result<T> =
    if (isSuccess) this else fallback()
