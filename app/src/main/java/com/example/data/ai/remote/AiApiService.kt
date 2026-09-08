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
    // P0 FIX: typed DTO — Map<String,Any> crashes Moshi (no Any adapter).
    @GET("api/v1/health")
    suspend fun getHealth(): Response<HealthResponseDto>

    // ── Content Moderation ────────────────────────────────
    // Backend ModerationController.cc reads BOTH query params (legacy) and JSON
    // body (JSON takes precedence). Keep the @Query variant for backward compat
    // and prefer the @Body variant for new callers (avoids URL length limits).
    @Deprecated("Use moderateContentJson; kept for backward compat")
    @POST("api/v1/moderation/check")
    suspend fun moderateContent(
        @Query("title") title: String,
        @Query("category") category: String,
        @Query("description") description: String,
        @Query("language") language: String
    ): Response<com.example.data.ai.dto.ContentModerationResponseDto>

    @POST("api/v1/moderation/check")
    suspend fun moderateContentJson(
        @Body request: com.example.data.ai.dto.ModerationCheckRequest
    ): Response<com.example.data.ai.dto.ContentModerationResponseDto>

    // ── Product Analysis ──────────────────────────────────
    @POST("api/v1/ai/products/analyze")
    suspend fun analyzeProduct(
        @Body request: ProductAnalysisRequestDto
    ): Response<ProductAnalysisResponseDto>

    @GET("api/v1/ai/product/{id}/score")
    suspend fun getProductScore(
        @Path("id") productId: String
    ): Response<ProductScoreDto>

    // ── Ranking ───────────────────────────────────────────
    @POST("api/v1/ai/feed/ranked")
    suspend fun getRankedFeed(
        @Body request: RankedFeedRequestDto
    ): Response<RankedFeedResponseDto>

    @POST("api/v1/ai/feed/signal")
    suspend fun sendRankingSignal(
        @Body request: RankingSignalRequestDto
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
    // Server returns envelope {notifications[], count} — never a bare list.
    @GET("api/v1/ai/notifications/{merchantId}")
    suspend fun getNotifications(
        @Path("merchantId") merchantId: String
    ): Response<NotificationsListResponseDto>

    @GET("api/v1/notifications")
    suspend fun getNotificationsList(): Response<NotificationsListResponseDto>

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
    // P0 FIX (reel 403): reels must pass `type=product` — default keeps old
    // callers safe while reel video+thumb explicitly send product.
    @Multipart
    @POST("api/v1/media/upload")
    suspend fun uploadMedia(
        @Query("type") type: String = "product",
        @Part file: okhttp3.MultipartBody.Part
    ): Response<MediaUploadResponseDto>

    @POST("api/v1/conversations/{conversationId}/messages")
    suspend fun sendConversationMessage(
        @Path("conversationId") conversationId: String,
        @Body request: SendMessageRequestDto
    ): Response<SendMessageResponseDto>

    @POST("api/v1/conversations/{conversationId}/read")
    suspend fun markConversationRead(
        @Path("conversationId") conversationId: String
    ): Response<ConversationReadDto>

    @POST("api/v1/conversations/{userId}")
    suspend fun getOrCreateConversation(
        @Path("userId") targetUserId: String
    ): Response<ConversationCreateResponseDto>

    // Server returns {call:{...}} and {calls:[...]} envelopes — never bare DTOs.
    @GET("api/v1/calls/history")
    suspend fun getCallHistory(): Response<CallsHistoryEnvelopeDto>

    @POST("api/v1/calls/initiate")
    suspend fun initiateCall(
        @Body request: InitiateCallRequestDto
    ): Response<InitiateCallEnvelopeDto>

    @POST("api/v1/calls/{callId}/end")
    suspend fun endCall(
        @Path("callId") callId: String,
        @Body request: EndCallRequestDto
    ): Response<CallActionResponseDto>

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
    // P0 FIX: typed — server returns {active,plan_id,status,current_period_end}.
    @POST("api/v1/payments/subscription/cancel")
    suspend fun cancelSubscription(): Response<com.example.data.ai.dto.SubscriptionStatusResponse>

    @GET("api/v1/payments/subscription/status")
    suspend fun getSubscriptionStatus(): Response<com.example.data.ai.dto.SubscriptionStatusResponse>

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
    // P0 FIX: typed — server returns {ok:true}.
    @POST("api/v1/notifications/read-all")
    suspend fun markAllNotificationsRead(): Response<OkResponseDto>

    // ── Sync ────────────────────────────────────────────
    @GET("api/v1/products")
    suspend fun getProducts(
        @Query("page") page: Int? = null,
        @Query("limit") limit: Int = 50,
        @Query("cursor") cursor: String? = null,
        @Query("merchant_id") merchantId: String? = null,
        @Query("category") category: String? = null,
        @Query("search") search: String? = null
    ): Response<List<com.example.data.ai.dto.ProductSyncDto>>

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
    ): Response<OkResponseDto>

    @GET("api/v1/reels")
    suspend fun getReels(
        @Query("page") page: Int? = null,
        @Query("limit") limit: Int = 50,
        @Query("cursor") cursor: String? = null,
        @Query("merchant_id") merchantId: String? = null
    ): Response<List<com.example.data.ai.dto.ReelSyncDto>>

    // P1 FIX: deep-link single-reel fetch — previously ReelViewScreen searched only
    // the local top-500 and showed "unavailable" for everything else.
    @GET("api/v1/reels/{id}")
    suspend fun getReelById(
        @Path("id") reelId: String
    ): Response<com.example.data.ai.dto.ReelSyncDto>

    @POST("api/v1/reels")
    suspend fun createReelOnServer(
        @Body request: com.example.data.ai.dto.CreateReelRequest
    ): Response<CreateReelResponseDto>

    // ── Messages ────────────────────────────────────────
    @GET("api/v1/messages")
    suspend fun getMessages(): Response<List<com.example.data.ai.dto.MessageConversationDto>>

    // ── Email Verification ──────────────────────────────
    // P0 FIX: typed — server returns {ok,message,verified}.
    @POST("api/v1/auth/verify-email")
    suspend fun verifyEmail(
        @Query("email") email: String,
        @Query("code") code: String
    ): Response<VerifyEmailResponseDto>

    // ── Users & Social (typed DTOs — Moshi has no adapter for Map<String, Any>) ──
    // Merchants discovery — backend GET /api/v1/users returns envelope
    // {users:[...], count, page, limit} (SocialController::listMerchants).
    @GET("api/v1/users")
    suspend fun getMerchants(
        @Query("page") page: Int? = null,
        @Query("limit") limit: Int = 50
    ): Response<MerchantsListResponseDto>

    // P0 FIX: server returns {ok:true} boolean — Map<String,String> crashed with JsonDataException.
    @POST("api/v1/users/follow")
    suspend fun followUser(
        @Body request: FollowRequestDto
    ): Response<FollowResponseDto>

    @DELETE("api/v1/users/follow/{followingId}")
    suspend fun unfollowUser(
        @Path("followingId") followingId: String
    ): Response<OkResponseDto>

    // P0 FIX: server returns full comment object {id,reel_id,...,timestamp:number}.
    @GET("api/v1/reels/{id}/comments")
    suspend fun getReelComments(
        @Path("id") reelId: String,
        @Query("limit") limit: Int = 200,
        @Query("offset") offset: Int = 0
    ): Response<CommentListResponseDto>

    @POST("api/v1/reels/{id}/comments")
    suspend fun addReelComment(
        @Path("id") reelId: String,
        @Body request: ReelCommentRequestDto
    ): Response<ReelCommentResponseDto>

    @POST("api/v1/reels/{id}/like")
    suspend fun likeReel(
        @Path("id") reelId: String,
        @Body request: ReelLikeRequestDto
    ): Response<ReelLikeResponseDto>

    // P1 view-count: server exposes views_count write-only. Debounced client
    // reporter calls this after a reel is visible >3s (1/user/day guard in
    // ExploreScreen via SharedPrefs). TODO(backend): confirm POST
    // /reels/{id}/view exists; if not, add Drogon route mirroring /like.
    @POST("api/v1/reels/{id}/view")
    suspend fun reportReelView(
        @Path("id") reelId: String
    ): Response<OkResponseDto>

    @DELETE("api/v1/reels/{id}")
    suspend fun deleteReelOnServer(
        @Path("id") reelId: String
    ): Response<OkResponseDto>
}
