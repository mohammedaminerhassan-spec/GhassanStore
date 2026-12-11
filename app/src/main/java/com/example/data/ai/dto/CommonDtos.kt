package com.example.data.ai.dto
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
@JsonClass(generateAdapter = true)
data class OkResponseDto(
    // M-27: fail-closed default. Was `= true`, so a missing/empty body
    // fabricated success. Field is wire-kept; absent now reads false.
    val ok: Boolean = false,
    val message: String = "",
    val status: String = "",
    @Json(name = "deduped") val deduped: Boolean = false,
    @Json(name = "views_count") val viewsCount: Int? = null,
    @Json(name = "queued") val queued: Boolean? = null,
    @Json(name = "durable") val durable: Boolean? = null
)
@JsonClass(generateAdapter = true)
data class FollowResponseDto(
    val ok: Boolean = false,
    // M-27: fail-closed default (was `= true`, fabricating a follow
    // relationship on any malformed/empty response).
    val following: Boolean = false,
    // Backend emits already_following (not "following"); without this field
    // the fabricate-true default above hid the already-following case.
    @Json(name = "already_following") val alreadyFollowing: Boolean = false,
    val message: String = ""
)
@JsonClass(generateAdapter = true)
data class CommentListResponseDto(
    val comments: List<ReelCommentResponseDto> = emptyList(),
    val count: Int = 0,
    val hasMore: Boolean = false
)
@JsonClass(generateAdapter = true)
data class ReelCommentResponseDto(
    val id: String = "",
    @Json(name = "reel_id") val reelId: String = "",
    @Json(name = "merchant_id") val merchantId: String = "",
    @Json(name = "merchant_name") val merchantName: String = "",
    @Json(name = "merchant_avatar") val merchantAvatar: String = "",
    val text: String = "",
    @Json(name = "image_url") val imageUrl: String = "",
    val timestamp: Long = 0L
)
@JsonClass(generateAdapter = true)
data class VerifyEmailRequestDto(
    @Json(name = "email") val email: String = "",
    @Json(name = "code") val code: String = ""
)
@JsonClass(generateAdapter = true)
data class VerifyEmailResponseDto(
    val ok: Boolean = false,
    val message: String = "",
    val verified: Boolean = false
)
@JsonClass(generateAdapter = true)
data class CreateReelResponseDto(
    val id: String = "",
    val message: String = "",
    val status: String = "",
    @Json(name = "moderation_status") val moderationStatus: String = "",
    @Json(name = "is_visible") val isVisible: Boolean = false,
    @Json(name = "video_uri") val videoUri: String = "",
    @Json(name = "thumbnail_uri") val thumbnailUri: String = "",
    @Json(name = "audio_uri") val audioUri: String = "",
    @Json(name = "product_id") val productId: String = "",
    @Json(name = "merchant_id") val merchantId: String = ""
)
@JsonClass(generateAdapter = true)
data class UpdateReelResponseDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "message") val message: String = "",
    @Json(name = "moderation_status") val moderationStatus: String? = null,
    @Json(name = "is_visible") val isVisible: Boolean? = null
)
// D-2: ProductScoreDto deleted (only caller was the deleted
// AiApiService.getProductScore endpoint / AiProductAnalysis chain).
@JsonClass(generateAdapter = true)
data class ConversationReadDto(
    @Json(name = "unreadCount") val unreadCount: Int = 0,
    @Json(name = "unread_count") val unreadCountSnake: Int = 0
) {
    // The backend emits either camelCase or snake_case depending on the
    // code path, never both. Summing them doubles the real count.
    val count: Int get() = maxOf(unreadCount, unreadCountSnake)
}
@JsonClass(generateAdapter = true)
data class ModerationCheckRequest(
    @Json(name = "title") val title: String = "",
    @Json(name = "category") val category: String = "",
    @Json(name = "description") val description: String = "",
    @Json(name = "language") val language: String = "ar"
)
@JsonClass(generateAdapter = true)
data class UpdateProductRequest(
    @Json(name = "title") val title: String? = null,
    @Json(name = "description") val description: String? = null,
    @Json(name = "category") val category: String? = null,
    @Json(name = "price") val price: Double? = null,
    // M-26: backend update accepts both (ProductController hasCurrency
    // pushSet("currency") and hasReels pushSet("reels_uri")); they were
    // missing here so edits to currency/reel could never be sent.
    @Json(name = "currency") val currency: String? = null,
    @Json(name = "quantity") val quantity: Int? = null,
    @Json(name = "logo_uri") val logoUri: String? = null,
    @Json(name = "images_uris") val imagesUris: String? = null,
    @Json(name = "reels_uri") val reelsUri: String? = null,
    // M1: field names mirror CreateProductRequest (AllAiDtos) / backend update.
    @Json(name = "latitude") val latitude: Double? = null,
    @Json(name = "longitude") val longitude: Double? = null,
    @Json(name = "address") val address: String? = null,
    @Json(name = "commercial_zone") val commercialZone: String? = null,
    @Json(name = "facebook_link") val facebookLink: String? = null,
    @Json(name = "instagram_link") val instagramLink: String? = null,
    @Json(name = "whatsapp_number") val whatsappNumber: String? = null,
    @Json(name = "barcode_value") val barcodeValue: String? = null,
    @Json(name = "barcode_image_uri") val barcodeImageUri: String? = null,
    @Json(name = "barcode_type") val barcodeType: String? = null
)

@JsonClass(generateAdapter = true)
data class UpdateProductResponseDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "message") val message: String = "",
    @Json(name = "moderation_status") val moderationStatus: String? = null,
    @Json(name = "is_visible") val isVisible: Boolean? = null
)
