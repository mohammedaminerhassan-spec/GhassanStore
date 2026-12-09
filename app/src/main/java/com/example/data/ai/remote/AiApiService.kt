package com.example.data.ai.remote
import com.example.data.ai.dto.*
import retrofit2.Response
import retrofit2.http.*
interface AiApiService {
    @GET("api/v1/health")
    suspend fun getHealth(): Response<HealthResponseDto>
    @POST("api/v1/moderation/check")
    suspend fun moderateContentJson(
        @Body request: com.example.data.ai.dto.ModerationCheckRequest
    ): Response<com.example.data.ai.dto.ContentModerationResponseDto>
    @POST("api/v1/ai/products/analyze")
    suspend fun analyzeProduct(
        @Body request: ProductAnalysisRequestDto
    ): Response<ProductAnalysisResponseDto>
    @GET("api/v1/ai/product/{id}/score")
    suspend fun getProductScore(
        @Path("id") productId: String
    ): Response<ProductScoreDto>
    @POST("api/v1/ai/feed/ranked")
    suspend fun getRankedFeed(
        @Body request: RankedFeedRequestDto
    ): Response<RankedFeedResponseDto>
    @POST("api/v1/ai/feed/signal")
    suspend fun sendRankingSignal(
        @Body request: RankingSignalRequestDto
    ): Response<Unit>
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
    @POST("api/v1/ai/recommendations")
    suspend fun getRecommendations(
        @Body request: RecommendationRequestDto
    ): Response<RecommendationResponseDto>
    @POST("api/v1/ai/vision/analyze")
    suspend fun analyzeImage(
        @Body request: VisionAnalysisRequestDto
    ): Response<VisionAnalysisResponseDto>
    @GET("api/v1/ai/analytics/report")
    suspend fun getAnalyticsReport(
        @Query("type") reportType: String = "WEEKLY"
    ): Response<AnalyticsResponseDto>
    @GET("api/v1/analytics/overview")
    suspend fun getDashboardOverview(
        @Query("period") period: String = "week"
    ): Response<DashboardOverviewDto>
    @POST("api/v1/ai/analytics/track")
    suspend fun trackEvent(
        @Body event: TrackEventRequestDto
    ): Response<Unit>
    @GET("api/v1/notifications")
    suspend fun getNotifications(
        @Query("merchantId") merchantId: String? = null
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
    @GET("api/v1/conversations")
    suspend fun getConversations(): Response<List<ConversationResponseDto>>
    @GET("api/v1/conversations/{conversationId}/messages")
    suspend fun getConversationMessages(
        @Path("conversationId") conversationId: String,
        @Query("limit") limit: Int = 50,
        @Query("offset") offset: Int = 0,
        @Query("cursor") cursor: String? = null
    ): Response<MessagesListResponseDto>
    @Multipart
    @POST("api/v1/media/upload")
    suspend fun uploadMedia(
        @Query("type") type: String = "product",
        @Part file: okhttp3.MultipartBody.Part
    ): Response<MediaUploadResponseDto>
    // Signs a direct upload to the object store. The backend answers 501
    // when the feature is not configured, and the device then keeps using
    // the upload endpoint above.
    @POST("api/v1/media/presign")
    suspend fun presignMedia(
        @Body request: PresignMediaRequestDto
    ): Response<PresignMediaResponseDto>
    // Confirms that the bytes reached the store and returns the public URL.
    @POST("api/v1/media/complete")
    suspend fun completeMedia(
        @Body request: CompleteMediaRequestDto
    ): Response<CompleteMediaResponseDto>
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
    @POST("api/v1/calls/initiate")
    suspend fun initiateCall(
        @Body request: InitiateCallRequestDto
    ): Response<InitiateCallEnvelopeDto>
    @POST("api/v1/calls/{callId}/end")
    suspend fun endCall(
        @Path("callId") callId: String,
        @Body request: EndCallRequestDto
    ): Response<CallActionResponseDto>
    @POST("api/v1/ai/salescoach/chat")
    suspend fun chatWithSalesCoach(
        @Body request: SalesCoachRequestDto
    ): Response<SalesCoachResponseDto>
    @POST("api/v1/ai/products/price-range")
    suspend fun suggestPriceRange(
        @Body request: PriceRangeRequestDto
    ): Response<PriceRangeResponseDto>
    @POST("api/v1/payments/subscription/cancel")
    suspend fun cancelSubscription(): Response<com.example.data.ai.dto.SubscriptionStatusResponse>
    @GET("api/v1/payments/subscription/status")
    suspend fun getSubscriptionStatus(): Response<com.example.data.ai.dto.SubscriptionStatusResponse>
    @POST("api/v1/payments/create-order")
    suspend fun createPayPalOrder(
        @Body request: com.example.data.ai.dto.PayPalCreateOrderRequest
    ): Response<com.example.data.ai.dto.PayPalCreateOrderResponse>
    @POST("api/v1/payments/capture-order")
    suspend fun capturePayPalOrder(
        @Body request: com.example.data.ai.dto.PayPalCaptureRequest
    ): Response<com.example.data.ai.dto.PayPalCaptureResponse>
    @POST("api/v1/notifications/read-all")
    suspend fun markAllNotificationsRead(): Response<OkResponseDto>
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
    @PUT("api/v1/products/{id}")
    suspend fun updateProductOnServer(
        @Path("id") productId: String,
        @Body request: com.example.data.ai.dto.UpdateProductRequest
    ): Response<com.example.data.ai.dto.UpdateProductResponseDto>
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
    @GET("api/v1/reels/{id}")
    suspend fun getReelById(
        @Path("id") reelId: String
    ): Response<com.example.data.ai.dto.ReelSyncDto>
    @POST("api/v1/reels")
    suspend fun createReelOnServer(
        @Body request: com.example.data.ai.dto.CreateReelRequest
    ): Response<CreateReelResponseDto>
    @POST("api/v1/auth/verify-email")
    suspend fun verifyEmail(
        @Query("email") email: String,
        @Query("code") code: String
    ): Response<VerifyEmailResponseDto>
    @GET("api/v1/users")
    suspend fun getMerchants(
        @Query("page") page: Int? = null,
        @Query("limit") limit: Int = 50
    ): Response<MerchantsListResponseDto>
    @POST("api/v1/users/follow")
    suspend fun followUser(
        @Body request: FollowRequestDto
    ): Response<FollowResponseDto>
    @DELETE("api/v1/users/follow/{followingId}")
    suspend fun unfollowUser(
        @Path("followingId") followingId: String
    ): Response<OkResponseDto>
    @GET("api/v1/reels/{id}/comments")
    suspend fun getReelComments(
        @Path("id") reelId: String,
        @Query("limit") limit: Int = 30,   // 200 was too heavy on device RAM and backend
        @Query("offset") offset: Int = 0
    ): Response<CommentListResponseDto>
    @POST("api/v1/reels/{id}/comments")
    suspend fun addReelComment(
        @Path("id") reelId: String,
        @Body request: ReelCommentRequestDto
    ): Response<ReelCommentResponseDto>
    @DELETE("api/v1/reels/{reelId}/comments/{commentId}")
    suspend fun deleteReelComment(
        @Path("reelId") reelId: String,
        @Path("commentId") commentId: String
    ): Response<OkResponseDto>
    @POST("api/v1/reels/{id}/like")
    suspend fun likeReel(
        @Path("id") reelId: String,
        @Body request: ReelLikeRequestDto
    ): Response<ReelLikeResponseDto>
    @POST("api/v1/reels/{id}/view")
    suspend fun reportReelView(
        @Path("id") reelId: String
    ): Response<OkResponseDto>
    @DELETE("api/v1/reels/{id}")
    suspend fun deleteReelOnServer(
        @Path("id") reelId: String
    ): Response<OkResponseDto>
    @retrofit2.http.PATCH("api/v1/reels/{id}")
    suspend fun updateReelDescription(
        @Path("id") reelId: String,
        @retrofit2.http.Body body: Map<String, String>
    ): Response<UpdateReelResponseDto>
}
