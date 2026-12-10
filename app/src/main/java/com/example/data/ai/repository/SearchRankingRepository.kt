package com.example.data.ai.repository
import android.util.Log
import com.example.data.ai.dto.RankedFeedRequestDto
import com.example.data.ai.local.AiCacheDao
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ProductEntity
import com.example.domain.model.ai.*
import com.example.domain.repository.ai.ISearchRankingRepository
import com.example.domain.repository.ai.RankingSignalUpdate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
class SearchRankingRepositoryImpl @Inject constructor(
    private val cacheDao: AiCacheDao,
    private val aiApiService: AiApiService
) : ISearchRankingRepository {
    private val TAG = "SearchRankingRepo"
    private val _feed = MutableStateFlow<List<RankedProduct>>(emptyList())
    private val feedsByUser = mutableMapOf<String?, List<RankedProduct>>()
    override suspend fun getRankedFeed(
        products: List<ProductEntity>,
        userProfile: UserInterestProfile?,
        section: FeedSection,
        page: Int,
        pageSize: Int
    ): Result<List<RankedProduct>> {
        return try {
            val backendResult = tryBackendRanking(products, userProfile, section, page, pageSize)
            if (backendResult != null) {
                val key = userProfile?.userId
                synchronized(feedsByUser) { feedsByUser[key] = backendResult }
                _feed.value = backendResult
                Result.success(backendResult)
            } else {
                Result.failure(Exception("Backend unavailable"))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    override suspend fun getRankingScore(productId: String): RankingScore? =
        synchronized(feedsByUser) {
            feedsByUser.values.flatten().firstOrNull { it.productId == productId }?.score
        } ?: _feed.value.firstOrNull { it.productId == productId }?.score
    override suspend fun updateRankingSignal(productId: String, signal: RankingSignalUpdate) {
        try {
            aiApiService.sendRankingSignal(
                com.example.data.ai.dto.RankingSignalRequestDto(
                    productId = productId,
                    signalType = signal.signalType.name,
                    value = signal.value.toDouble(),
                    userId = signal.userId ?: ""
                )
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not send signal: ${e.message}")
        }
    }
    override fun observeRankedFeed(userId: String?): Flow<List<RankedProduct>> {
        synchronized(feedsByUser) {
            feedsByUser[userId]?.let { cached -> _feed.value = cached }
        }
        return _feed.asStateFlow()
    }
    override suspend fun invalidateRankingCache(productId: String) {
        cacheDao.deleteByKey("ranking_$productId")
        synchronized(feedsByUser) {
            feedsByUser.forEach { (k, v) -> feedsByUser[k] = v.filterNot { it.productId == productId } }
        }
        _feed.value = _feed.value.filterNot { it.productId == productId }
    }
    private suspend fun tryBackendRanking(
        products: List<ProductEntity>,
        userProfile: UserInterestProfile?,
        section: FeedSection,
        page: Int,
        pageSize: Int
    ): List<RankedProduct>? {
        return try {
            val request = RankedFeedRequestDto(
                product_ids = products.map { it.id },
                user_id = userProfile?.userId,
                section = section.name,
                page = page,
                page_size = pageSize,
                user_interests = userProfile?.viewedCategories?.keys?.toList()
            )
            val response = aiApiService.getRankedFeed(request)
            if (response.isSuccessful) {
                response.body()?.items?.map { dto ->
                    RankedProduct(
                        productId = dto.product_id,
                        rankPosition = dto.rank_position,
                        score = RankingScore(
                            productId = dto.product_id,
                            imageQualityScore = dto.image_quality_score,
                            titleQualityScore = 0.5f,
                            descriptionQualityScore = 0.5f,
                            ctrScore = dto.ctr_score,
                            favoritesScore = 0f,
                            sharesScore = 0f,
                            viewsScore = 0f,
                            engagementScore = dto.engagement_score,
                            conversionRateScore = 0f,
                            freshnessScore = dto.freshness_score,
                            sellerReputationScore = dto.seller_rep_score,
                            userAffinityScore = dto.user_affinity_score,
                            categoryPopularityScore = 0.5f,
                            spamScore = 0f,
                            reportCountPenalty = 0f,
                            negativeFeedbackPenalty = 0f,
                            finalScore = dto.final_score,
                            isPromoted = dto.is_promoted,
                            isFlagged = dto.is_flagged
                        ),
                        feedSection = FeedSection.values().firstOrNull { it.name == dto.feed_section } ?: section
                    )
                }
            } else null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Backend ranking unavailable: ${e.message}")
            null
        }
    }
}
