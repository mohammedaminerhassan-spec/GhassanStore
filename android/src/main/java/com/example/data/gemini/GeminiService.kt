package com.example.data.gemini

import android.util.Log
import com.example.data.ai.dto.ChatMessageDto
import com.example.data.ai.dto.PriceRangeRequestDto
import com.example.data.ai.dto.SalesCoachRequestDto
import com.example.data.ai.remote.AiApiService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GeminiService @Inject constructor(
    private val aiApiService: AiApiService
) {
    private val TAG = "GeminiService"

    suspend fun analyzeReelsAndGenerateDescription(
        title: String,
        category: String,
        userDescription: String,
        targetLanguageName: String
    ): Result<ModerationResult> = withContext(Dispatchers.IO) {
        try {
            // P1 moderation contract: backend accepts both query (legacy) + JSON
            // (preferred, takes precedence server-side). Use the JSON body variant
            // to avoid URL length limits on description.
            val response = aiApiService.moderateContentJson(
                com.example.data.ai.dto.ModerationCheckRequest(
                    title = title,
                    category = category,
                    description = userDescription,
                    language = targetLanguageName
                )
            )
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) {
                    return@withContext Result.success(ModerationResult(
                        isSafe = body.is_safe,
                        reason = body.reason,
                        generatedDescription = body.generated_description
                    ))
                }
            }
            Result.failure(Exception("فشل التحقق من المحتوى: ${response.code()}"))
        } catch (e: Exception) {
            Log.e(TAG, "Backend moderation call failed", e)
            Result.failure(Exception("فشل الاتصال بخادم الذكاء الاصطناعي: ${e.message}"))
        }
    }

    suspend fun chatWithSalesCoach(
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
            val historyDtos = chatHistory.map { (sender, msg) ->
                com.example.data.ai.dto.ChatMessageDto(sender = sender, message = msg)
            }
            val request = SalesCoachRequestDto(
                merchant_name = merchantName,
                products_count = productsCount,
                reels_count = reelsCount,
                followers_count = followersCount,
                message = userMessage,
                history = historyDtos,
                language = targetLanguageName,
                products = products,
                reels = reels,
                total_views = totalViews,
                total_likes = totalLikes
            )
            val response = aiApiService.chatWithSalesCoach(request)
            if (response.isSuccessful) {
                val reply = response.body()?.reply
                if (!reply.isNullOrBlank()) {
                    Log.i(TAG, "SalesCoach: using backend response")
                    return@withContext Result.success(reply)
                }
            }
            Result.failure(Exception("فشل الحصول على رد من مساعد المبيعات: ${response.code()}"))
        } catch (e: Exception) {
            Log.w(TAG, "Backend SalesCoach call failed: ${e.message}")
            Result.failure(Exception("فشل الاتصال بخدمة مساعد المبيعات: ${e.message}"))
        }
    }

    suspend fun suggestCompetitivePriceRange(
        title: String,
        description: String,
        category: String,
        targetLanguageName: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val request = PriceRangeRequestDto(
                title = title,
                description = description,
                category = category,
                language = targetLanguageName
            )
            val response = aiApiService.suggestPriceRange(request)
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) {
                    Log.i(TAG, "PriceRange: using backend response")
                    return@withContext Result.success("${body.price_range}\n${body.advice}")
                }
            }
            Result.failure(Exception("فشل تحليل الأسعار: ${response.code()}"))
        } catch (e: Exception) {
            Log.w(TAG, "Backend PriceRange call failed: ${e.message}")
            Result.failure(Exception("فشل الاتصال بخدمة تحليل الأسعار: ${e.message}"))
        }
    }
}

data class ModerationResult(
    val isSafe: Boolean,
    val reason: String,
    val generatedDescription: String
)