package com.example.data.ai.remote

import com.example.data.ai.dto.*
import retrofit2.Response
import retrofit2.http.*

// ══════════════════════════════════════════════════════════
// AI API SERVICE — Retrofit Interface
// Maps to the C++ Drogon Backend endpoints.
// All endpoints have offline fallback in implementations.
// ══════════════════════════════════════════════════════════

interface AiApiService {

    // ── Health Check ──────────────────────────────────────
    @GET("api/v1/health")
    suspend fun getHealth(): Response<Map<String, Any>>

    // ── Content Moderation ────────────────────────────────
    @POST("api/v1/moderation/check")
    suspend fun moderateContent(
        @Query("title") title: String,
        @Query("category") category: String,
        @Query("description") description: String,
        @Query("language") language: String
    ): Response<com.example.data.ai.dto.ContentModerationResponseDto>

    // ── Product Analysis ──────────────────────────────────
    @POST("api/v1/ai/products/analyze")
    suspend fun analyzeProduct(
        @Body request: ProductAnalysisRequestDto
    ): Response<ProductAnalysisResponseDto>

    @GET("api/v1/ai/product/{id}/score")
    suspend fun getProductScore(
        @Path("id") productId: String
    ): Response<Map<String, Float>>

    // ── Ranking ───────────────────────────────────────────
    @POST("api/v1/ai/feed/ranked")
    suspend fun getRankedFeed(
        @Body request: RankedFeedRequestDto
    ): Response<RankedFeedResponseDto>

    @POST("api/v1/ai/feed/signal")
    suspend fun sendRankingSignal(
        @Body request: Map<String, Any>
    ): Response<Unit>

    // ── Semantic Search ───────────────────────────────────
    @POST("api/v1/ai/search")
    suspend fun search(
        @Body request: SearchRequestDto
    ): Response<SearchResponseDto>

    @GET("api/v1/ai/search/autocomplete")
    suspend fun autocomplete(
        @Query("q") query: String,
        @Query("limit") limit: Int = 5
    ): Response<List<SuggestionDto>>

    @GET("api/v1/ai/search/trending")
    suspend fun getTrending(
        @Query("limit") limit: Int = 10
    ): Response<List<String>>

    // ── Recommendations ───────────────────────────────────
    @POST("api/v1/ai/recommendations")
    suspend fun getRecommendations(
        @Body request: RecommendationRequestDto
    ): Response<RecommendationResponseDto>

    // ── Vision AI ─────────────────────────────────────────
    @POST("api/v1/ai/vision/analyze")
    suspend fun analyzeImage(
        @Body request: VisionAnalysisRequestDto
    ): Response<VisionAnalysisResponseDto>

    // ── Analytics ─────────────────────────────────────────
    @GET("api/v1/ai/analytics/report")
    suspend fun getAnalyticsReport(
        @Query("type") reportType: String = "WEEKLY"
    ): Response<AnalyticsResponseDto>

    @POST("api/v1/ai/analytics/track")
    suspend fun trackEvent(
        @Body event: TrackEventRequestDto
    ): Response<Unit>

    // ── Notifications ─────────────────────────────────────
    @GET("api/v1/ai/notifications/{merchantId}")
    suspend fun getNotifications(
        @Path("merchantId") merchantId: String
    ): Response<List<NotificationResponseDto>>

    @POST("api/v1/notifications/{id}/read")
    suspend fun markNotificationRead(
        @Path("id") notificationId: String
    ): Response<Unit>

    @DELETE("api/v1/notifications/{id}")
    suspend fun deleteNotification(
        @Path("id") notificationId: String
    ): Response<Unit>

    // ── Conversations ─────────────────────────────────
    @GET("api/v1/conversations")
    suspend fun getConversations(): Response<List<ConversationResponseDto>>

    @GET("api/v1/conversations/{conversationId}/messages")
    suspend fun getConversationMessages(
        @Path("conversationId") conversationId: String,
        @Query("limit") limit: Int = 50,
        @Query("offset") offset: Int = 0
    ): Response<MessagesListResponseDto>

    // ── Media Upload ──────────────────────────────────────
    @Multipart
    @POST("api/v1/media/upload")
    suspend fun uploadMedia(
        @Part file: okhttp3.MultipartBody.Part
    ): Response<MediaUploadResponseDto>

    // Raw bytes upload (videos/audio) — backend reads raw body, ?filename= sets extension
    @POST("api/v1/media/upload")
    suspend fun uploadMediaRaw(
        @Query("filename") filename: String,
        @Body body: okhttp3.RequestBody
    ): Response<MediaUploadResponseDto>

    @POST("api/v1/conversations/{conversationId}/messages")
    suspend fun sendConversationMessage(
        @Path("conversationId") conversationId: String,
        @Body request: SendMessageRequestDto
    ): Response<SendMessageResponseDto>

    @POST("api/v1/conversations/{conversationId}/read")
    suspend fun markConversationRead(
        @Path("conversationId") conversationId: String
    ): Response<Map<String, Int>>

    @POST("api/v1/conversations/{userId}")
    suspend fun getOrCreateConversation(
        @Path("userId") targetUserId: String
    ): Response<ConversationCreateResponseDto>

    @GET("api/v1/calls/history")
    suspend fun getCallHistory(): Response<List<CallHistoryDto>>

    @POST("api/v1/calls/initiate")
    suspend fun initiateCall(
        @Body request: InitiateCallRequestDto
    ): Response<InitiateCallResponseDto>

    @POST("api/v1/calls/{callId}/end")
    suspend fun endCall(
        @Path("callId") callId: String,
        @Body request: EndCallRequestDto
    ): Response<Map<String, String>>

    // ── Sales Coach (routes through backend to Gemini) ─
    @POST("api/v1/ai/salescoach/chat")
    suspend fun chatWithSalesCoach(
        @Body request: SalesCoachRequestDto
    ): Response<SalesCoachResponseDto>

    // ── Price Range Suggestion ─────────────────────────
    @POST("api/v1/ai/products/price-range")
    suspend fun suggestPriceRange(
        @Body request: PriceRangeRequestDto
    ): Response<PriceRangeResponseDto>

    // ── Subscription ────────────────────────────────────
    @POST("api/v1/subscription/cancel")
    suspend fun cancelSubscription(): Response<Map<String, Any>>

    @GET("api/v1/payments/subscription/{userId}")
    suspend fun getSubscriptionStatus(
        @Path("userId") userId: String = ""
    ): Response<com.example.data.ai.dto.SubscriptionStatusResponse>

    // ── PayPal Payments ────────────────────────────────
    @POST("api/v1/payments/create-order")
    suspend fun createPayPalOrder(
        @Body request: com.example.data.ai.dto.PayPalCreateOrderRequest
    ): Response<com.example.data.ai.dto.PayPalCreateOrderResponse>

    @POST("api/v1/payments/capture-order")
    suspend fun capturePayPalOrder(
        @Body request: com.example.data.ai.dto.PayPalCaptureRequest
    ): Response<com.example.data.ai.dto.PayPalCaptureResponse>

    // ── Notifications ──────────────────────────────────
    @POST("api/v1/notifications/read-all")
    suspend fun markAllNotificationsRead(): Response<Map<String, Any>>

    // ── Sync ────────────────────────────────────────────
    @GET("api/v1/products")
    suspend fun getProducts(
        @Query("page") page: Int = 1,
        @Query("limit") limit: Int = 50
    ): Response<com.example.data.ai.dto.ProductsListResponseDto>

    @POST("api/v1/products")
    suspend fun createProductOnServer(
        @Body request: com.example.data.ai.dto.CreateProductRequest
    ): Response<com.example.data.ai.dto.CreateProductResponse>

    @GET("api/v1/products/{id}")
    suspend fun getProductById(
        @Path("id") productId: String
    ): Response<com.example.data.ai.dto.ProductSyncDto>

    @DELETE("api/v1/products/{id}")
    suspend fun deleteProductOnServer(
        @Path("id") productId: String
    ): Response<Map<String, Any>>

    @POST("api/v1/products/{id}/purchase")
    suspend fun purchaseProduct(
        @Path("id") productId: String,
        @Body request: com.example.data.ai.dto.PurchaseRequestDto
    ): Response<com.example.data.ai.dto.PurchaseResponseDto>

    @GET("api/v1/reels")
    suspend fun getReels(
        @Query("page") page: Int = 1,
        @Query("limit") limit: Int = 50
    ): Response<com.example.data.ai.dto.ReelsListResponseDto>

    @POST("api/v1/reels")
    suspend fun createReelOnServer(
        @Body request: com.example.data.ai.dto.CreateReelRequest
    ): Response<Map<String, Any>>

    // ── Messages ────────────────────────────────────────
    @GET("api/v1/messages")
    suspend fun getMessages(): Response<List<com.example.data.ai.dto.MessageConversationDto>>

    // ── Commercial Zones (المناطق التجارية) ──────────────
    @GET("api/v1/zones")
    suspend fun getZones(): Response<com.example.data.ai.dto.ZonesResponseDto>

    // ── Merchant discovery — all registered users ─────────
    @GET("api/v1/users")
    suspend fun getUsers(): Response<com.example.data.ai.dto.UsersResponseDto>

    // ── Email Verification ──────────────────────────────
    @POST("api/v1/auth/verify-email")
    suspend fun verifyEmail(
        @Query("email") email: String,
        @Query("code") code: String
    ): Response<Map<String, Any>>

    // ── Users & Social ──────────────────────────────────
    @POST("api/v1/users/follow")
    suspend fun followUser(
        @Body request: Map<String, String>
    ): Response<Map<String, Any>>

    @DELETE("api/v1/users/follow/{followingId}")
    suspend fun unfollowUser(
        @Path("followingId") followingId: String
    ): Response<Map<String, Any>>
}
