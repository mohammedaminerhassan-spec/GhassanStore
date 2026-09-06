package com.example.data.groq

import android.util.Log
import com.example.data.ai.remote.AiApiService
import com.example.data.ai.dto.SalesCoachRequestDto
import com.example.data.ai.dto.ChatMessageDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * GroqService — P0.2 FIX: Android no longer calls https://api.groq.com directly with BuildConfig.GROQ_API_KEY
 * All AI calls go via backend: Android -> authenticated backend -> Groq (with auth + quota + rate limit)
 * See audit P0.2: BuildConfig.GEMINI/GROQ removed from APK, domains removed from network_security_config
 */
@Singleton
class GroqService @Inject constructor(
    private val aiApiService: AiApiService
) {
    private val TAG = "GroqService"

    suspend fun sendMessage(
        userMessage: String,
        chatHistory: List<Pair<String, String>> = emptyList(),
        storeContext: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            // Backend-proxied: use salesCoach endpoint which internally uses Groq via g_groq->chat
            // This ensures auth + per-user quota + timeout on server side.
            // Root-cause fix: storeContext was accepted but dropped. The DTO
            // has no free-form context field, so fold it into the message —
            // no contract change, context reaches the model.
            val effectiveMessage = if (storeContext.isBlank()) userMessage
            else "[Store context: ${storeContext.take(1000)}]\n$userMessage".take(4000)
            val historyDtos = chatHistory.map { (sender, msg) ->
                ChatMessageDto(sender = sender, message = msg)
            }
            val request = SalesCoachRequestDto(
                merchant_name = "",
                products_count = 0,
                reels_count = 0,
                followers_count = 0,
                message = effectiveMessage,
                history = historyDtos,
                language = "ar",
                products = emptyList(),
                reels = emptyList(),
                total_views = 0,
                total_likes = 0
            )
            val response = aiApiService.chatWithSalesCoach(request)
            if (response.isSuccessful) {
                val reply = response.body()?.reply
                if (!reply.isNullOrBlank()) return@withContext Result.success(reply)
            }
            Result.failure(Exception("فشل الاتصال بخدمة الذكاء الاصطناعي عبر الخادم"))
        } catch (e: Exception) {
            Log.e(TAG, "Backend Groq proxy error: ${e.message}", e)
            Result.failure(Exception("فشل الاتصال بخدمة الذكاء الاصطناعي: ${e.message}"))
        }
    }

    suspend fun generateMarkdownReport(title: String, content: String): Result<String> = withContext(Dispatchers.IO) {
        sendMessage("أنشئ تقرير Markdown: $title\n$content")
    }

    suspend fun generateArchitectureDiagram(description: String): Result<String> = withContext(Dispatchers.IO) {
        sendMessage("صمم مخطط Mermaid لـ: $description")
    }
}
