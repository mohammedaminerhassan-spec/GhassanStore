package com.example.data.ai.remote
import com.example.data.ai.dto.*
import retrofit2.Response
import retrofit2.http.*
interface AiApiService {
    @POST("api/v1/moderation/check")
    suspend fun moderateContentJson(
        @Body request: com.example.data.ai.dto.ModerationCheckRequest
    ): Response<com.example.data.ai.dto.ContentModerationResponseDto>
    @GET("api/v1/analytics/overview")
    suspend fun getDashboardOverview(
        @Query("period") period: String = "week"
    ): Response<DashboardOverviewDto>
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
    @POST("api/v1/media/presign")
    suspend fun presignMedia(
        @Body request: PresignMediaRequestDto
    ): Response<PresignMediaResponseDto>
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
    @POST("api/v1/ai/salescoach/chat")
    suspend fun chatWithSalesCoach(
        @Body request: SalesCoachRequestDto
    ): Response<SalesCoachResponseDto>
    @POST("api/v1/ai/products/price-range")
    suspend fun suggestPriceRange(
        @Body request: PriceRangeRequestDto
    ): Response<PriceRangeResponseDto>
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
        @Body request: VerifyEmailRequestDto
    ): Response<VerifyEmailResponseDto>
    @POST("api/v1/auth/request-email-verification")
    suspend fun requestEmailVerification(
        @Body request: com.example.data.ai.dto.RequestEmailVerificationRequestDto
    ): Response<com.example.data.ai.dto.OkResponseDto>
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
        @Query("limit") limit: Int = 30,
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
