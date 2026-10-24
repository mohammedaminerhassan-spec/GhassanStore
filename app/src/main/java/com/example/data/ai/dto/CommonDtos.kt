package com.example.data.ai.dto
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
@JsonClass(generateAdapter = true)
data class OkResponseDto(
    val ok: Boolean = true,
    val message: String = "",
    val status: String = "",
    @Json(name = "deduped") val deduped: Boolean = false,
    @Json(name = "views_count") val viewsCount: Int? = null,
    @Json(name = "queued") val queued: Boolean? = null,
    @Json(name = "durable") val durable: Boolean? = null
)
@JsonClass(generateAdapter = true)
data class IdResponseDto(
    val id: String = "",
    val message: String = "",
    val status: String = ""
)
@JsonClass(generateAdapter = true)
data class HealthResponseDto(
    val status: String = "",
    val db: String = "",
    val redis: Boolean = false,
    val workers: Map<String, Int> = emptyMap()
)
@JsonClass(generateAdapter = true)
data class FollowResponseDto(
    val ok: Boolean = false,
    val following: Boolean = true,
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
@JsonClass(generateAdapter = true)
data class CallActionResponseDto(
    val message: String = "",
    val status: String = ""
)
@JsonClass(generateAdapter = true)
data class ProductScoreDto(
    val product_id: String = "",
    val score: Float = 0f,
    @Json(name = "overall_score") val overallScore: Float = 0f
)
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
    @Json(name = "quantity") val quantity: Int? = null,
    @Json(name = "logo_uri") val logoUri: String? = null,
    @Json(name = "images_uris") val imagesUris: String? = null
)

@JsonClass(generateAdapter = true)
data class UpdateProductResponseDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "message") val message: String = "",
    @Json(name = "moderation_status") val moderationStatus: String? = null,
    @Json(name = "is_visible") val isVisible: Boolean? = null
)
