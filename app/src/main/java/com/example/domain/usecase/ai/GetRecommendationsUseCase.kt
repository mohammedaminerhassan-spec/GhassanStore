package com.example.domain.usecase.ai

import com.example.domain.model.ai.RecommendationFeed
import com.example.domain.model.ai.RecommendationType
import com.example.domain.model.ai.UserInterestProfile
import com.example.domain.repository.ai.IRecommendationRepository
import javax.inject.Inject

class GetRecommendationsUseCase @Inject constructor(
    private val repository: IRecommendationRepository
) {
    suspend operator fun invoke(
        userId: String?,
        userProfile: UserInterestProfile? = null,
        types: List<RecommendationType> = listOf(
            RecommendationType.TRENDING,
            RecommendationType.RECOMMENDED_FOR_YOU,
            RecommendationType.SIMILAR_PRODUCTS,
            RecommendationType.CUSTOMERS_ALSO_VIEWED
        ),
        limitPerSection: Int = 8
    ): Result<RecommendationFeed> =
        repository.getRecommendations(userId, userProfile, types, limitPerSection)

    suspend fun recordView(productId: String, userId: String?) =
        repository.recordInteraction(productId, userId, RecommendationType.CUSTOMERS_ALSO_VIEWED)
}
