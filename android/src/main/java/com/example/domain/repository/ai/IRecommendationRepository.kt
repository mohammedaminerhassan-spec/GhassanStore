package com.example.domain.repository.ai

import com.example.domain.model.ai.RecommendationFeed
import com.example.domain.model.ai.RecommendationType
import com.example.domain.model.ai.UserInterestProfile
import kotlinx.coroutines.flow.Flow

interface IRecommendationRepository {
    suspend fun getRecommendations(
        userId: String?,
        userProfile: UserInterestProfile?,
        types: List<RecommendationType> = RecommendationType.values().toList(),
        limitPerSection: Int = 10
    ): Result<RecommendationFeed>

    fun observeRecommendations(userId: String?): Flow<RecommendationFeed?>
    suspend fun recordInteraction(productId: String, userId: String?, type: RecommendationType)
    suspend fun updateUserProfile(profile: UserInterestProfile)
    suspend fun clearUserProfile(userId: String)
}
