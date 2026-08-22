package com.example.data.groq

import com.example.BuildConfig
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * عميل Groq — كل الطلبات تمر عبر backend proxy:
 *   POST {BASE_URL}/api/v1/ai/groq/chat
 *
 * لا يوجد أي استدعاء مباشر لـ api.groq.com من التطبيق: المفتاح يجب أن يبقى
 * على السيرفر فقط (أي مفتاح داخل BuildConfig يمكن استخراجه من الـ APK).
 */
object GroqService {

    private const val TAG = "GroqService"

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * يرسل رسالة نصية مع سياق المتجر عبر backend proxy ويُرجع رد الذكاء الاصطناعي.
     *
     * @param userMessage   رسالة المستخدم
     * @param chatHistory   سجل المحادثة السابق (مزدوج: role + content)
     * @param storeContext  معلومات المتجر (عدد المنتجات، الريلز، اسم التاجر)
     */
    suspend fun sendMessage(
        userMessage: String,
        chatHistory: List<Pair<String, String>> = emptyList(),
        storeContext: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        val backendUrl = try {
            BuildConfig.BASE_URL.trimEnd('/') + "/api/v1/ai/groq/chat"
        } catch (_: Exception) { "" }
        if (!backendUrl.startsWith("http")) {
            return@withContext Result.failure(Exception("خدمة الذكاء الاصطناعي غير متوفرة"))
        }

        try {
            Log.d(TAG, "Groq via backend proxy: $backendUrl")
            // History is sent as a real JSON array (never pre-serialised to a string).
            val historyArray = JSONArray().apply {
                chatHistory.takeLast(10).forEach { (role, content) ->
                    put(JSONObject().apply { put("role", role); put("content", content) })
                }
            }
            val body = JSONObject().apply {
                put("message", userMessage)
                put("store_context", storeContext)
                put("history", historyArray)
            }.toString().toRequestBody("application/json".toMediaType())

            val request = Request.Builder()
                .url(backendUrl)
                .header("Content-Type", "application/json")
                .post(body)
                .build()

            client.newCall(request).execute().use { response ->
                val responseBody = response.body?.string() ?: ""
                if (!response.isSuccessful) {
                    Log.w(TAG, "Backend Groq proxy failed ${response.code}: $responseBody")
                    return@withContext Result.failure(Exception("خطأ في الاتصال (${response.code})"))
                }
                val json = JSONObject(responseBody)
                // Backend returns { "content": "..." } or similar
                val content = when {
                    json.has("content") -> json.getString("content")
                    json.has("response") -> json.getString("response")
                    json.has("message") -> json.getString("message")
                    else -> ""
                }
                if (content.isNotBlank()) Result.success(content.trim())
                else Result.failure(Exception("رد فارغ من خدمة الذكاء الاصطناعي"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "GroqService error: ${e.message}", e)
            Result.failure(Exception("فشل الاتصال بخدمة الذكاء الاصطناعي: ${e.message}"))
        }
    }
}
