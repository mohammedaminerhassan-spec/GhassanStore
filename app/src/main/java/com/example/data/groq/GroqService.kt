package com.example.data.groq

import android.util.Log
import com.example.data.ai.remote.AiApiService
import com.example.data.ai.dto.SalesCoachRequestDto
import com.example.data.ai.dto.ChatMessageDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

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
