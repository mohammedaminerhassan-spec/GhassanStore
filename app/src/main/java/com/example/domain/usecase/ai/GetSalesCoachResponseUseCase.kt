package com.example.domain.usecase.ai

import com.example.core.domain.AppError
import com.example.core.domain.Result
import com.example.data.gemini.GeminiService
import com.example.data.gemini.ModerationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

class GetSalesCoachResponseUseCase @Inject constructor(
    private val geminiService: GeminiService
) {
    suspend fun getCoachResponse(
        merchantName: String,
        productsCount: Int,
        reelsCount: Int,
        followersCount: Int,
        userMessage: String,
        chatHistory: List<Pair<String, String>>,
        targetLanguageName: String,
        products: List<com.example.data.ai.dto.ProductContextDto> = emptyList(),
        reels: List<com.example.data.ai.dto.ReelContextDto> = emptyList(),
        totalViews: Int = 0,
        totalLikes: Int = 0
    ): Result<String> = withContext(Dispatchers.IO) {
        geminiService.chatWithSalesCoach(
            merchantName = merchantName,
            productsCount = productsCount,
            reelsCount = reelsCount,
            followersCount = followersCount,
            userMessage = userMessage,
            chatHistory = chatHistory,
            targetLanguageName = targetLanguageName,
            products = products,
            reels = reels,
            totalViews = totalViews,
            totalLikes = totalLikes
        ).toAppResult()
    }

    suspend fun moderateContent(
        title: String,
        description: String,
        category: String,
        targetLanguageName: String
    ): Result<ModerationResult> = withContext(Dispatchers.IO) {
        geminiService.analyzeReelsAndGenerateDescription(
            title = title,
            category = category,
            userDescription = description,
            targetLanguageName = targetLanguageName
        ).toAppResult()
    }

    suspend fun getPriceSuggestion(
        title: String,
        description: String,
        category: String,
        targetLanguageName: String
    ): Result<String> = withContext(Dispatchers.IO) {
        geminiService.suggestCompetitivePriceRange(
            title = title,
            description = description,
            category = category,
            targetLanguageName = targetLanguageName
        ).toAppResult()
    }

    private fun <D> kotlin.Result<D>.toAppResult(): Result<D> = fold(
        onSuccess = { Result.Success(it) },
        onFailure = { Result.Error(AppError.Unknown(it)) }
    )
}
