package com.example.domain.repository.ai

import com.example.data.database.ProductEntity
import com.example.domain.model.ai.FeedSection
import com.example.domain.model.ai.RankedProduct
import com.example.domain.model.ai.RankingScore
import com.example.domain.model.ai.UserInterestProfile
import kotlinx.coroutines.flow.Flow

interface ISearchRankingRepository {
    suspend fun getRankedFeed(
        products: List<ProductEntity>,
        userProfile: UserInterestProfile?,
        section: FeedSection = FeedSection.MAIN_FEED,
        page: Int = 0,
        pageSize: Int = 20
    ): Result<List<RankedProduct>>

    suspend fun getRankingScore(productId: String): RankingScore?
    suspend fun updateRankingSignal(productId: String, signal: RankingSignalUpdate)
    fun observeRankedFeed(userId: String?): Flow<List<RankedProduct>>
    suspend fun invalidateRankingCache(productId: String)
}

data class RankingSignalUpdate(
    val productId: String,
    val signalType: SignalType,
    val value: Float,
    val userId: String? = null
)

enum class SignalType { VIEW, CLICK, FAVORITE, SHARE, REPORT, PURCHASE }
