package com.example.domain.usecase.ai
import com.example.core.domain.AppError
import com.example.core.domain.AppErrorMapper
import com.example.core.domain.Result
import com.example.data.ai.remote.AiApiService
import com.example.data.ai.dto.SalesCoachRequestDto
import com.example.data.ai.dto.ChatMessageDto
import com.example.data.ai.dto.ProductContextDto
import com.example.data.ai.dto.ReelContextDto
import com.example.data.ai.dto.ModerationCheckRequest
import com.example.data.ai.dto.ContentModerationResponseDto
import com.example.data.ai.dto.PriceRangeRequestDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
class GetSalesCoachResponseUseCase @Inject constructor(
    private val aiApiService: AiApiService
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
        try {
            val req = SalesCoachRequestDto(
                merchant_name = merchantName,
                products_count = productsCount,
                reels_count = reelsCount,
                followers_count = followersCount,
                message = userMessage,
                history = chatHistory.map { ChatMessageDto(it.first, it.second) },
                language = targetLanguageName,
                products = products,
                reels = reels,
                total_views = totalViews,
                total_likes = totalLikes
            )
            val res = aiApiService.chatWithSalesCoach(req)
            if (res.isSuccessful && !res.body()?.reply.isNullOrEmpty()) {
                Result.Success(res.body()!!.reply)
            } else {
                Result.Error(AppErrorMapper.fromHttpCode(res.code()))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            // F-41: typed leaves (Timeout/NoConnection/…) instead of raw Unknown.
            Result.Error(AppErrorMapper.fromThrowable(e))
        }
    }
    suspend fun moderateContent(
        title: String,
        description: String,
        category: String,
        targetLanguageName: String
    ): Result<ContentModerationResponseDto> = withContext(Dispatchers.IO) {
        try {
            val req = ModerationCheckRequest(
                title = title,
                category = category,
                description = description,
                language = targetLanguageName
            )
            val res = aiApiService.moderateContentJson(req)
            val body = res.body()
            if (res.isSuccessful && body != null) {
                Result.Success(body)
            } else {
                Result.Error(AppErrorMapper.fromHttpCode(res.code()))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            // F-41: typed leaves (Timeout/NoConnection/…) instead of raw Unknown.
            Result.Error(AppErrorMapper.fromThrowable(e))
        }
    }
    suspend fun getPriceSuggestion(
        title: String,
        description: String,
        category: String,
        targetLanguageName: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val req = PriceRangeRequestDto(
                title = title,
                category = category,
                description = description,
                language = targetLanguageName
            )
            val res = aiApiService.suggestPriceRange(req)
            if (res.isSuccessful && res.body() != null) {
                Result.Success(res.body()!!.price_range)
            } else {
                Result.Error(AppErrorMapper.fromHttpCode(res.code()))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            // F-41: typed leaves (Timeout/NoConnection/…) instead of raw Unknown.
            Result.Error(AppErrorMapper.fromThrowable(e))
        }
    }
}
