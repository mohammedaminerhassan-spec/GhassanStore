package com.example.data.ai.dto

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * P0 FIX — Typed responses replacing Map<String, Any/String>.
 * Moshi codegen has NO adapter for `Any`, so any `Response<Map<String,Any>>`
 * throws `IllegalArgumentException: Platform class Any requires explicit JsonAdapter`
 * on the FIRST successful call. Every generic map return type is replaced here
 * with a tolerant typed DTO (all fields have defaults → never crashes on
 * missing/extra keys, forward/backward compatible).
 */

@JsonClass(generateAdapter = true)
data class OkResponseDto(
    val ok: Boolean = true,
    val message: String = "",
    val status: String = ""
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
    // Server sends epoch millis as NUMBER — accept both via raw Long default.
    // Parsed leniently: Moshi coerces numbers; strings fall back to 0 via adapter if annotated.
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
    val status: String = ""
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
    val count: Int get() = unreadCount + unreadCountSnake
}

// P1 moderation contract: backend ModerationController.cc accepts both query
// params (legacy) and JSON body (preferred — JSON takes precedence server-side).
// New callers must use this @Body DTO to avoid URL length limits on description.
@JsonClass(generateAdapter = true)
data class ModerationCheckRequest(
    @Json(name = "title") val title: String = "",
    @Json(name = "category") val category: String = "",
    @Json(name = "description") val description: String = "",
    @Json(name = "language") val language: String = "ar"
)
