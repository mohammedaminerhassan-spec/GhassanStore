package com.example.data.ai.dto

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

// ── Ranking DTOs ──────────────────────────────────────────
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

// ── Search DTOs ───────────────────────────────────────────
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

// ── Recommendation DTOs ───────────────────────────────────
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
    val algorithm: String,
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

// ── Vision DTOs ───────────────────────────────────────────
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
    val issues: List<String>
)

// ── Content Moderation DTOs ────────────────────────────────
@JsonClass(generateAdapter = true)
data class ContentModerationResponseDto(
    val is_safe: Boolean,
    val reason: String,
    val violations: List<String>,
    val generated_description: String,
    val confidence_score: Float
)

@JsonClass(generateAdapter = true)
data class ImageAnalysisResponseDto(
    val is_safe: Boolean,
    val reason: String,
    val violations: List<String>,
    val generated_description: String,
    val confidence_score: Float
)

// ── Notification DTOs ─────────────────────────────────────
@JsonClass(generateAdapter = true)
data class NotificationResponseDto(
    val id: String,
    val recipient_id: String,
    val type: String,
    val priority: String,
    val title: String,
    val message: String,
    val action_label: String?,
    val action_route: String?,
    val metadata: Map<String, String>,
    val generated_at: Long,
    val scheduled_for: Long?,
    @Json(name = "is_read") val isRead: Boolean,
    val source: String
)

typealias NotificationDto = NotificationResponseDto

// ── Messages DTOs ─────────────────────────────────────
@JsonClass(generateAdapter = true)
data class MessageConversationDto(
    @Json(name = "id") val id: String,
    @Json(name = "name") val name: String,
    @Json(name = "avatarInitial") val avatarInitial: String,
    @Json(name = "avatarColor") val avatarColor: String,
    @Json(name = "lastMessage") val lastMessage: String,
    @Json(name = "time") val time: String,
    @Json(name = "unreadCount") val unreadCount: Int = 0,
    @Json(name = "isOnline") val isOnline: Boolean = false,
    @Json(name = "otherUserId") val otherUserId: String = "",
    @Json(name = "otherUserAvatar") val otherUserAvatar: String = ""
)

// ── Sales Coach DTOs ──────────────────────────────────
@JsonClass(generateAdapter = true)
data class ChatMessageDto(
    val sender: String, // "user" or "ai"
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

// ── Price Range DTOs ──────────────────────────────────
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

// ── PayPal DTOs ────────────────────────────────────────────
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

// ── Server list response wrappers ────────────────────────
// Backend returns {"products":[...]} and {"reels":[...]}, not a raw JSON array.
@JsonClass(generateAdapter = true)
data class ProductsListResponseDto(
    @Json(name = "products") val products: List<ProductSyncDto> = emptyList(),
    @Json(name = "page") val page: Int = 1,
    @Json(name = "limit") val limit: Int = 0,
    @Json(name = "count") val count: Int = 0
)

@JsonClass(generateAdapter = true)
data class ReelsListResponseDto(
    @Json(name = "reels") val reels: List<ReelSyncDto> = emptyList(),
    @Json(name = "page") val page: Int = 1,
    @Json(name = "count") val count: Int = 0
)

// ── Product Sync DTOs ─────────────────────────────────
@JsonClass(generateAdapter = true)
data class PurchaseRequestDto(
    @Json(name = "quantity") val quantity: Int = 1
)

@JsonClass(generateAdapter = true)
data class PurchaseResponseDto(
    @Json(name = "remaining") val remaining: Int = 0,
    @Json(name = "success") val success: Boolean = false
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
    @Json(name = "merchant_phone") val merchantPhone: String = "",
    @Json(name = "latitude") val latitude: Double = 0.0,
    @Json(name = "longitude") val longitude: Double = 0.0,
    @Json(name = "address") val address: String = "",
    @Json(name = "commercial_zone") val commercialZone: String = "",
    @Json(name = "facebook_link") val facebookLink: String = "",
    @Json(name = "instagram_link") val instagramLink: String = "",
    @Json(name = "whatsapp_number") val whatsappNumber: String = ""
)

@JsonClass(generateAdapter = true)
data class ProductSyncDto(
    @Json(name = "id") val id: String,
    @Json(name = "title") val title: String,
    @Json(name = "description") val description: String = "",
    @Json(name = "price") val price: Double,
    @Json(name = "currency") val currency: String = "MAD",
    @Json(name = "category") val category: String,
    @Json(name = "quantity") val quantity: Int = 0,
    @Json(name = "logo_uri") val logoUri: String = "",
    @Json(name = "merchant_id") val merchantId: String,
    @Json(name = "merchant_name") val merchantName: String = "",
    @Json(name = "created_at") val createdAt: String = ""
)

@JsonClass(generateAdapter = true)
data class ReelSyncDto(
    @Json(name = "id") val id: String,
    @Json(name = "product_id") val productId: String = "",
    @Json(name = "video_uri") val videoUri: String,
    @Json(name = "thumbnail_uri") val thumbnailUri: String = "",
    @Json(name = "audio_uri") val audioUri: String = "",
    @Json(name = "description") val description: String = "",
    @Json(name = "views_count") val viewsCount: Int = 0,
    @Json(name = "likes_count") val likesCount: Int = 0,
    @Json(name = "merchant_id") val merchantId: String,
    @Json(name = "merchant_name") val merchantName: String = "",
    @Json(name = "merchant_avatar") val merchantAvatar: String = "",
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
    @Json(name = "merchant_name") val merchantName: String = "",
    @Json(name = "merchant_avatar") val merchantAvatar: String = ""
)

// ── Commercial Zones (المناطق التجارية) ──────────────────
@JsonClass(generateAdapter = true)
data class ZoneDto(
    @Json(name = "name") val name: String,
    @Json(name = "region") val region: String,
    @Json(name = "latitude") val latitude: Double = 0.0,
    @Json(name = "longitude") val longitude: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class ZonesResponseDto(
    @Json(name = "zones") val zones: List<ZoneDto> = emptyList(),
    @Json(name = "count") val count: Int = 0
)

// ── Merchant discovery (GET /api/v1/users) ──────────────
@JsonClass(generateAdapter = true)
data class MerchantSyncDto(
    @Json(name = "id") val id: String,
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
data class UsersResponseDto(
    @Json(name = "users") val users: List<MerchantSyncDto> = emptyList(),
    @Json(name = "count") val count: Int = 0
)

@JsonClass(generateAdapter = true)
data class CreateProductResponse(
    @Json(name = "id") val id: String,
    @Json(name = "title") val title: String = ""
)
