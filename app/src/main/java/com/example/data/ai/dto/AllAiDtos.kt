package com.example.data.ai.dto
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
@JsonClass(generateAdapter = true)
data class RankingSignalRequestDto(
    @Json(name = "product_id") val productId: String = "",
    @Json(name = "signal_type") val signalType: String = "",
    @Json(name = "value") val value: Double = 0.0,
    @Json(name = "user_id") val userId: String = ""
)
@JsonClass(generateAdapter = true)
data class RankedFeedRequestDto(
    val product_ids: List<String>,
    val user_id: String?,
    val section: String,
    val page: Int,
    val page_size: Int,
    val user_interests: List<String>?
)
@JsonClass(generateAdapter = true)
data class RankedFeedResponseDto(
    val section: String,
    val total: Int,
    val page: Int,
    val has_next_page: Boolean,
    val items: List<RankedProductDto>
)
@JsonClass(generateAdapter = true)
data class RankedProductDto(
    val product_id: String,
    val rank_position: Int,
    val final_score: Float,
    val image_quality_score: Float,
    val ctr_score: Float,
    val engagement_score: Float,
    val freshness_score: Float,
    val seller_rep_score: Float,
    val user_affinity_score: Float,
    val is_promoted: Boolean,
    val is_flagged: Boolean,
    val feed_section: String
)
@JsonClass(generateAdapter = true)
data class SearchRequestDto(
    val query: String,
    val page: Int,
    val page_size: Int,
    val category: String?,
    val min_price: Double?,
    val max_price: Double?,
    val sort_by: String,
    val typo_correction: Boolean,
    val synonyms: Boolean,
    val lang: String
)
@JsonClass(generateAdapter = true)
data class SearchResponseDto(
    val query: String,
    val corrected_query: String?,
    val detected_language: String,
    val total_results: Int,
    val page: Int,
    val page_size: Int,
    val has_next_page: Boolean,
    val results: List<SearchHitDto>,
    val suggestions: List<SuggestionDto>,
    val related_searches: List<String>,
    val search_duration_ms: Long
)
@JsonClass(generateAdapter = true)
data class SearchHitDto(
    val product_id: String,
    val title: String,
    val description: String,
    val category: String,
    val price: Double,
    val currency: String,
    val logo_uri: String,
    val merchant_name: String,
    val relevance_score: Float,
    val matched_tokens: List<String>,
    val ranking_score: Float
)
@JsonClass(generateAdapter = true)
data class SuggestionDto(
    val text: String,
    val type: String,
    val score: Float,
    val product_count: Int?
)
@JsonClass(generateAdapter = true)
data class RecommendationRequestDto(
    val user_id: String?,
    val viewed_product_ids: List<String>,
    val favorite_product_ids: List<String>,
    val category_interests: List<String>,
    val types: List<String>,
    val limit_per_section: Int
)
@JsonClass(generateAdapter = true)
data class RecommendationResponseDto(
    val user_id: String?,
    val generated_at: Long,
    val sections: List<RecommendationSectionDto>
)
@JsonClass(generateAdapter = true)
data class RecommendationSectionDto(
    val type: String,
    val title: String,
    val subtitle: String?,
    val algorithm: String = "",
    val items: List<RecommendedProductDto>
)
@JsonClass(generateAdapter = true)
data class RecommendedProductDto(
    val product_id: String,
    val title: String,
    val price: Double,
    val currency: String,
    val logo_uri: String,
    val merchant_name: String,
    val category: String,
    val confidence_score: Float,
    val reason_code: String,
    val reason_label: String
)
@JsonClass(generateAdapter = true)
data class VisionAnalysisRequestDto(
    val image_base64: String,
    val mime_type: String,
    val product_id: String?,
    val provider: String = "GEMINI_VISION"
)
@JsonClass(generateAdapter = true)
data class VisionAnalysisResponseDto(
    val image_score: Float,
    val is_blurry: Boolean,
    val blur_score: Float,
    val lighting_score: Float,
    val background_score: Float,
    val visibility_score: Float,
    val angle_score: Float,
    val is_cropped: Boolean,
    val appears_fake: Boolean,
    val fake_confidence: Float,
    val resolution_width: Int,
    val resolution_height: Int,
    val resolution_quality: String,
    val issues: List<String>,
    val authoritative: Boolean = true,
    val availability: String = "enabled"
)
@JsonClass(generateAdapter = true)
data class ContentModerationResponseDto(
    val is_safe: Boolean = true,
    val reason: String = "",
    val violations: List<String> = emptyList(),
    val generated_description: String = "",
    val confidence_score: Float = 0.5f,
    // evaluated=false + verdict="unavailable" is how the backend signals that the
    // moderation provider itself failed (not that the content was rejected).
    val evaluated: Boolean = true,
    val verdict: String = ""
) {
    /** True when the provider was unreachable, i.e. a retry may succeed. */
    val providerUnavailable: Boolean get() = !evaluated || verdict == "unavailable"
}
@JsonClass(generateAdapter = true)
data class ImageAnalysisResponseDto(
    val is_safe: Boolean = true,
    val reason: String = "",
    val violations: List<String> = emptyList(),
    val generated_description: String = "",
    val confidence_score: Float = 0.5f,
    // Reported by POST /api/v1/ai/analyze-images. Without them the repository
    // could not tell "the provider analysed nothing" apart from "safe".
    @Json(name = "images_analyzed") val imagesAnalyzed: Boolean = true,
    @Json(name = "image_count") val imageCount: Int = 0
)
@JsonClass(generateAdapter = true)
data class NotificationResponseDto(
    val id: String = "",
    val recipient_id: String = "",
    val type: String = "INFO",
    val priority: String = "normal",
    val title: String = "",
    @Json(name = "body") val body: String = "",
    val message: String = "",
    val action_label: String? = null,
    val action_route: String? = null,
    val metadata: Map<String, String> = emptyMap(),
    val generated_at: Long = 0L,
    @Json(name = "created_at") val createdAt: Long = 0L,
    val scheduled_for: Long? = null,
    @Json(name = "is_read") val isRead: Boolean = false,
    val source: String = "server"
) {
    val displayMessage: String get() = message.ifBlank { body }
    val eventAt: Long get() = if (generated_at != 0L) generated_at else createdAt
}
@JsonClass(generateAdapter = true)
data class NotificationsListResponseDto(
    val notifications: List<NotificationResponseDto> = emptyList(),
    val count: Int = 0
)
typealias NotificationDto = NotificationResponseDto
@JsonClass(generateAdapter = true)
data class MessageConversationDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "name") val name: String = "",
    @Json(name = "avatarInitial") val avatarInitial: String = "",
    @Json(name = "avatarColor") val avatarColor: String = "#6200EE",
    @Json(name = "lastMessage") val lastMessage: String = "",
    @Json(name = "time") val time: String = "",
    @Json(name = "unreadCount") val unreadCount: Int = 0,
    @Json(name = "isOnline") val isOnline: Boolean = false,
    @Json(name = "otherUserId") val otherUserId: String = "",
    @Json(name = "otherUserAvatar") val otherUserAvatar: String = ""
)
@JsonClass(generateAdapter = true)
data class ChatMessageDto(
    val sender: String,
    val message: String
)
@JsonClass(generateAdapter = true)
data class ProductContextDto(
    val id: String,
    val title: String,
    val description: String,
    val price: Double,
    val currency: String,
    val category: String,
    val image_url: String = ""
)
@JsonClass(generateAdapter = true)
data class ReelContextDto(
    val id: String,
    val description: String,
    val views: Int,
    val likes: Int,
    val thumbnail_url: String = ""
)
@JsonClass(generateAdapter = true)
data class SalesCoachRequestDto(
    val merchant_name: String,
    val products_count: Int,
    val reels_count: Int,
    val followers_count: Int,
    val message: String,
    val history: List<ChatMessageDto>,
    val language: String = "العربية",
    val products: List<ProductContextDto> = emptyList(),
    val reels: List<ReelContextDto> = emptyList(),
    val total_views: Int = 0,
    val total_likes: Int = 0
)
@JsonClass(generateAdapter = true)
data class SalesCoachResponseDto(
    val reply: String,
    val is_business_plan: Boolean = false
)
@JsonClass(generateAdapter = true)
data class PriceRangeRequestDto(
    val title: String,
    val description: String,
    val category: String,
    val language: String = "العربية"
)
@JsonClass(generateAdapter = true)
data class PriceRangeResponseDto(
    val price_range: String,
    val advice: String
)
@JsonClass(generateAdapter = true)
data class PayPalCreateOrderRequest(
    val plan_id: String
)
@JsonClass(generateAdapter = true)
data class PayPalCreateOrderResponse(
    @Json(name = "order_id") val orderId: String,
    @Json(name = "status") val status: String,
    @Json(name = "approval_url") val approvalUrl: String
)
@JsonClass(generateAdapter = true)
data class PayPalCaptureRequest(
    val order_id: String
)
@JsonClass(generateAdapter = true)
data class PayPalCaptureResponse(
    val success: Boolean,
    val status: String = ""
)
@JsonClass(generateAdapter = true)
data class SubscriptionStatusResponse(
    @Json(name = "active") val active: Boolean,
    @Json(name = "plan_id") val planId: String = "",
    @Json(name = "status") val status: String = "",
    @Json(name = "current_period_end") val currentPeriodEnd: String = ""
)
@JsonClass(generateAdapter = true)
data class SubscriptionPlansResponse(
    val plans: List<SubscriptionPlan>
)
@JsonClass(generateAdapter = true)
data class SubscriptionPlan(
    val id: String,
    val name: String,
    val price: Double,
    val currency: String,
    val interval: String,
    val features: List<String>
)
@JsonClass(generateAdapter = true)
data class CreateProductRequest(
    @Json(name = "id") val id: String = "",
    @Json(name = "title") val title: String,
    @Json(name = "description") val description: String = "",
    @Json(name = "price") val price: Double,
    @Json(name = "currency") val currency: String = "MAD",
    @Json(name = "category") val category: String,
    @Json(name = "quantity") val quantity: Int = 0,
    @Json(name = "logo_uri") val logoUri: String = "",
    @Json(name = "images_uris") val imagesUris: String = "",
    @Json(name = "reels_uri") val reelsUri: String = "",
    @Json(name = "merchant_id") val merchantId: String = "",
    @Json(name = "merchant_name") val merchantName: String = "",
    @Json(name = "latitude") val latitude: Double = 0.0,
    @Json(name = "longitude") val longitude: Double = 0.0,
    @Json(name = "address") val address: String = "",
    @Json(name = "commercial_zone") val commercialZone: String = "",
    @Json(name = "facebook_link") val facebookLink: String = "",
    @Json(name = "instagram_link") val instagramLink: String = "",
    @Json(name = "whatsapp_number") val whatsappNumber: String = "",
    @Json(name = "barcode_value") val barcodeValue: String = "",
    @Json(name = "barcode_image_uri") val barcodeImageUri: String = "",
    @Json(name = "barcode_type") val barcodeType: String = ""
)
@JsonClass(generateAdapter = true)
data class ProductSyncDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "title") val title: String = "",
    @Json(name = "description") val description: String = "",
    @Json(name = "price") val price: Double = 0.0,
    @Json(name = "currency") val currency: String = "MAD",
    @Json(name = "category") val category: String = "",
    @Json(name = "quantity") val quantity: Int = 0,
    @Json(name = "logo_uri") val logoUri: String = "",
    @Json(name = "images_uris") val imagesUris: String = "",
    @Json(name = "reels_uri") val reelsUri: String = "",
    @Json(name = "merchant_id") val merchantId: String = "",
    @Json(name = "merchant_name") val merchantName: String = "",
    @Json(name = "latitude") val latitude: Double = 0.0,
    @Json(name = "longitude") val longitude: Double = 0.0,
    @Json(name = "address") val address: String = "",
    @Json(name = "commercial_zone") val commercialZone: String = "",
    @Json(name = "facebook_link") val facebookLink: String = "",
    @Json(name = "instagram_link") val instagramLink: String = "",
    @Json(name = "whatsapp_number") val whatsappNumber: String = "",
    @Json(name = "merchant_phone") val merchantPhone: String = "",
    @Json(name = "likes") val likes: Int = 0,
    @Json(name = "rating") val rating: Float = 4.8f,
    @Json(name = "date_added") val dateAdded: Long = 0,
    @Json(name = "barcode_value") val barcodeValue: String = "",
    @Json(name = "barcode_image_uri") val barcodeImageUri: String = "",
    @Json(name = "barcode_type") val barcodeType: String = "",
    @Json(name = "created_at") val createdAt: String = "",
    // The feed endpoint truncates the marketing description to keep the page
    // small and flags it here. The detail endpoint returns the full text.
    @Json(name = "description_truncated") val descriptionTruncated: Boolean = false
)
@JsonClass(generateAdapter = true)
data class ReelSyncDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "product_id") val productId: String = "",
    @Json(name = "video_uri") val videoUri: String = "",
    @Json(name = "description") val description: String = "",
    @Json(name = "thumbnail_uri") val thumbnailUri: String = "",
    @Json(name = "audio_uri") val audioUri: String = "",
    @Json(name = "views_count") val viewsCount: Int = 0,
    @Json(name = "likes_count") val likesCount: Int = 0,
    @Json(name = "merchant_id") val merchantId: String = "",
    @Json(name = "merchant_name") val merchantName: String = "",
    @Json(name = "merchant_avatar") val merchantAvatar: String = "",
    @Json(name = "is_visible") val isVisible: Boolean = true,
    @Json(name = "date_added") val dateAdded: Long = 0,
    @Json(name = "created_at") val createdAt: String = ""
)
@JsonClass(generateAdapter = true)
data class CreateReelRequest(
    @Json(name = "id") val id: String = "",
    @Json(name = "product_id") val productId: String = "",
    @Json(name = "video_uri") val videoUri: String,
    @Json(name = "thumbnail_uri") val thumbnailUri: String = "",
    @Json(name = "audio_uri") val audioUri: String = "",
    @Json(name = "description") val description: String = "",
    @Json(name = "merchant_id") val merchantId: String = "",
    @Json(name = "merchant_name") val merchantName: String = ""
)
@JsonClass(generateAdapter = true)
data class CreateProductResponse(
    @Json(name = "id") val id: String,
    @Json(name = "title") val title: String = "",
    @Json(name = "moderation_status") val moderationStatus: String = "approved",
    @Json(name = "is_visible") val isVisible: Boolean = true
)
@JsonClass(generateAdapter = true)
data class MerchantSyncDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "name") val name: String = "",
    @Json(name = "email") val email: String = "",
    @Json(name = "phone") val phone: String = "",
    @Json(name = "avatar_uri") val avatarUri: String = "",
    @Json(name = "cover_uri") val coverUri: String = "",
    @Json(name = "followers_count") val followersCount: Int = 0,
    @Json(name = "products_count") val productsCount: Int = 0,
    @Json(name = "reels_count") val reelsCount: Int = 0,
    @Json(name = "is_verified") val isVerified: Boolean = false,
    @Json(name = "has_subscription") val hasSubscription: Boolean = false
)
@JsonClass(generateAdapter = true)
data class MerchantsListResponseDto(
    @Json(name = "users") val users: List<MerchantSyncDto> = emptyList(),
    @Json(name = "count") val count: Int = 0,
    @Json(name = "page") val page: Int = 1,
    @Json(name = "limit") val limit: Int = 50
)
