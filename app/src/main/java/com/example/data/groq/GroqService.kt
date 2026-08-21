package com.example.data.groq

import android.util.Log
import com.example.BuildConfig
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
 * GroqService — يستخدم Groq Cloud API (meta-llama/llama-4-scout-17b-16e-instruct)
 * وهو سريع جداً مقارنة بـ GPT ومجاني في الاستخدام الأساسي.
 *
 * للحصول على API Key: https://console.groq.com → Create API Key
 * ثم أضف: GROQ_API_KEY=gsk_xxxx  في ملف .env الموجود في جذر المشروع.
 */
object GroqService {

    private const val TAG = "GroqService"
    private const val BASE_URL = "https://api.groq.com/openai/v1/chat/completions"

    // نموذج سريع ومجاني — يمكن تغييره بـ "llama-3.3-70b-versatile" للردود الأقوى
    private const val MODEL = "meta-llama/llama-4-scout-17b-16e-instruct"

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * يرسل رسالة نصية مع سياق المتجر ويُرجع رد الذكاء الاصطناعي.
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
        // 1) Try backend proxy first (secure — key stays on server, works with Neon + Docker + Cloudflare)
        try {
            val backendUrl = try { BuildConfig.BASE_URL.trimEnd('/') + "/api/v1/ai/groq/chat" } catch (e: Exception) { "" }
            if (backendUrl.isNotBlank() && backendUrl.startsWith("http")) {
                Log.d(TAG, "Trying backend Groq proxy: $backendUrl")
                val historyJson = JSONArray().apply {
                    chatHistory.takeLast(10).forEach { (role, content) ->
                        put(JSONObject().apply { put("role", role); put("content", content) })
                    }
                }.toString()
                val backendBody = JSONObject().apply {
                    put("message", userMessage)
                    put("store_context", storeContext)
                    put("history", historyJson)
                }.toString().toRequestBody("application/json".toMediaType())
                val backendReq = Request.Builder().url(backendUrl).header("Content-Type", "application/json").post(backendBody).build()
                val backendResp = client.newCall(backendReq).execute()
                val backendRespBody = backendResp.body?.string() ?: ""
                if (backendResp.isSuccessful) {
                    val bj = JSONObject(backendRespBody)
                    // Backend returns { "content": "...", "response": "..." } or similar
                    val content = when {
                        bj.has("content") -> bj.getString("content")
                        bj.has("response") -> bj.getString("response")
                        bj.has("message") -> bj.getString("message")
                        else -> ""
                    }
                    if (content.isNotBlank()) {
                        Log.d(TAG, "Backend Groq proxy succeeded")
                        return@withContext Result.success(content.trim())
                    }
                } else {
                    Log.w(TAG, "Backend Groq proxy failed ${backendResp.code}: $backendRespBody — falling back to direct")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Backend proxy exception: ${e.message} — fallback to direct Groq", e)
        }

        // 2) Fallback: direct Groq (requires GROQ_API_KEY in .env — leaks in APK, use only for local testing)
        val apiKey = try { BuildConfig.GROQ_API_KEY } catch (e: Exception) { "" }

        if (apiKey.isBlank() || apiKey == "YOUR_GROQ_API_KEY_HERE") {
            Log.e(TAG, "GROQ_API_KEY not configured and backend proxy unavailable")
            return@withContext Result.failure(Exception("خدمة الذكاء الاصطناعي غير مكونة — تأكد من تشغيل backend Docker أو إضافة GROQ_API_KEY في .env"))
        }

        try {
            val messagesArray = JSONArray().apply {
                // System prompt — سياق المتجر
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", buildSystemPrompt(storeContext))
                })
                // سجل المحادثة السابق
                chatHistory.takeLast(10).forEach { (role, content) ->
                    put(JSONObject().apply {
                        put("role", role)
                        put("content", content)
                    })
                }
                // رسالة المستخدم الحالية
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", userMessage)
                })
            }

            val requestBody = JSONObject().apply {
                put("model", MODEL)
                put("messages", messagesArray)
                put("max_tokens", 1024)
                put("temperature", 0.7)
            }.toString().toRequestBody("application/json".toMediaType())

            val request = Request.Builder()
                .url(BASE_URL)
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .post(requestBody)
                .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string() ?: ""

            if (!response.isSuccessful) {
                Log.e(TAG, "Groq API error ${response.code}: $responseBody")
                return@withContext Result.failure(Exception("خطأ في الاتصال (${response.code})"))
            }

            val json = JSONObject(responseBody)
            val content = json
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")

            Result.success(content.trim())

        } catch (e: Exception) {
            Log.e(TAG, "GroqService error: ${e.message}", e)
            Result.failure(Exception("فشل الاتصال بخدمة الذكاء الاصطناعي: ${e.message}"))
        }
    }

    /**
     * يولد ملف MD (Markdown) عن المتجر أو منتج معين
     */
    suspend fun generateMarkdownReport(
        title: String,
        content: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val apiKey = try { BuildConfig.GROQ_API_KEY } catch (e: Exception) { "" }

        if (apiKey.isBlank() || apiKey == "YOUR_GROQ_API_KEY_HERE") {
            Log.e(TAG, "GROQ_API_KEY not configured")
            return@withContext Result.failure(Exception("مفتاح API غير مكون، يرجى إضافة GROQ_API_KEY في ملف .env"))
        }

        try {
            val messagesArray = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", """
                        أنت مساعد خبير في إنشاء تقارير Markdown احترافية.
                        قم بإنشاء تقرير MD كامل وجميل بناءً على المدخلات.
                        استخدم العناوين، القوائم، الجداول، والأقسام المنظمة.
                    """.trimIndent())
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", "العنوان: $title\n\nالمحتوى: $content\n\nقم بإنشاء تقرير Markdown احترافي.")
                })
            }

            val requestBody = JSONObject().apply {
                put("model", MODEL)
                put("messages", messagesArray)
                put("max_tokens", 2048)
                put("temperature", 0.5)
            }.toString().toRequestBody("application/json".toMediaType())

            val request = Request.Builder()
                .url(BASE_URL)
                .header("Authorization", "Bearer $apiKey")
                .post(requestBody)
                .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string() ?: ""

            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception("Error ${response.code}"))
            }

            val json = JSONObject(responseBody)
            val mdContent = json
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")

            Result.success(mdContent.trim())
        } catch (e: Exception) {
            Log.e(TAG, "generateMarkdownReport error: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * يرسم مخططاً معمارياً (نصي) باستخدام Mermaid.js
     */
    suspend fun generateArchitectureDiagram(
        description: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val apiKey = try { BuildConfig.GROQ_API_KEY } catch (e: Exception) { "" }

        if (apiKey.isBlank() || apiKey == "YOUR_GROQ_API_KEY_HERE") {
            Log.e(TAG, "GROQ_API_KEY not configured")
            return@withContext Result.failure(Exception("مفتاح API غير مكون، يرجى إضافة GROQ_API_KEY في ملف .env"))
        }

        try {
            val messagesArray = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", """
                        أنت خبير في Mermaid.js. قم بإنشاء رسوم بيانية معمارية احترافية.
                        استخدم graph TD, sequenceDiagram, classDiagram حسب الحاجة.
                        المخرجات يجب أن تكون كود Mermaid.js فقط داخل ```mermaid ```.
                    """.trimIndent())
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", "صمم مخططاً معمارياً لـ: $description")
                })
            }

            val requestBody = JSONObject().apply {
                put("model", MODEL)
                put("messages", messagesArray)
                put("max_tokens", 2048)
                put("temperature", 0.4)
            }.toString().toRequestBody("application/json".toMediaType())

            val request = Request.Builder()
                .url(BASE_URL)
                .header("Authorization", "Bearer $apiKey")
                .post(requestBody)
                .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string() ?: ""

            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception("Error ${response.code}"))
            }

            val json = JSONObject(responseBody)
            val diagram = json
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")

            Result.success(diagram.trim())
        } catch (e: Exception) {
            Log.e(TAG, "generateArchitectureDiagram error: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * System Prompt يُخبر الـ AI بسياق التطبيق
     */
    private fun buildSystemPrompt(storeContext: String): String = """
        أنت مساعد ذكي احترافي لتطبيق Ghassanstore — منصة بيع متقدمة في المغرب.
        
        مهمتك:
        - تحليل أداء المتجر (المنتجات، الريلز، المبيعات)
        - تقديم نصائح عملية لزيادة المبيعات والانتشار
        - الإجابة على أسئلة التجار بالعربية الدارجة المغربية أو الفصحى حسب السؤال
        - تحليل الفيديوهات والمنتجات المرفقة في السياق
        - إنشاء تقارير Markdown احترافية
        - رسم مخططات معمارية باستخدام Mermaid.js
        
        $storeContext
        
        قواعد:
        - ردودك مختصرة وعملية (لا تطول بلا فائدة)
        - استخدم نقاط للتوضيح عند الحاجة
        - كن محترفاً لكن ودياً
        - إذا لم تعرف الجواب، قل ذلك بصراحة
    """.trimIndent()
}
