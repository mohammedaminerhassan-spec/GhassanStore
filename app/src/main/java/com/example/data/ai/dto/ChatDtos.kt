package com.example.data.ai.dto

import com.example.core.di.FlexibleLong
import com.example.core.di.FlexibleString
import com.example.data.websocket.ChatMessageDto
import com.example.data.websocket.ProductShareDto
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

fun ApiMessageDto.toChatMessageDto() = ChatMessageDto(
    id = id,
    senderId = senderId,
    senderName = senderName,
    senderAvatar = senderAvatar,
    text = text,
    messageType = messageType,
    mediaUrl = mediaUrl,
    durationSeconds = durationSeconds,
    fileName = fileName,
    fileSize = fileSize,
    mimeType = mimeType,
    thumbnailUrl = thumbnailUrl,
    conversationSeq = conversationSeq,
    isRead = isRead,
    createdAt = createdAt,
    product = product?.toProductShareDto()
)

fun ApiProductShareDto.toProductShareDto() = ProductShareDto(
    id = id, title = title, price = price, currency = currency, image = image
)

@JsonClass(generateAdapter = true)
data class ConversationResponseDto(
    val id: String,
    val name: String,
    val otherUserId: String = "",
    val otherUserAvatar: String = "",
    val otherUserOnline: Boolean = false,
    val lastMessage: String = "",
    val time: String = "",
    val unreadCount: Int = 0
)

@JsonClass(generateAdapter = true)
data class ApiMessageDto(
    val id: String = "",
    val senderId: String = "",
    val senderName: String = "",
    val senderAvatar: String = "",
    val text: String = "",
    val messageType: String = "text",
    val mediaUrl: String = "",
    val durationSeconds: Int = 0,
    val fileName: String = "",
    val fileSize: Long = 0,
    val mimeType: String = "",
    val thumbnailUrl: String = "",
    val conversationSeq: Long = 0L,
    val isRead: Boolean = false,
    // Server sends epoch millis as NUMBER; accept both forms.
    @FlexibleString val createdAt: String = "",
    val product: ApiProductShareDto? = null
)

@JsonClass(generateAdapter = true)
data class ApiProductShareDto(
    val id: String = "",
    val title: String = "",
    val price: Double = 0.0,
    val currency: String = "MAD",
    val image: String = ""
)

@JsonClass(generateAdapter = true)
data class MessagesListResponseDto(
    val messages: List<ApiMessageDto>? = null,
    val hasMore: Boolean = false
)

@JsonClass(generateAdapter = true)
data class SendMessageRequestDto(
    @Json(name = "idempotency_key") val idempotencyKey: String = "",
    val text: String = "",
    val messageType: String = "text",
    val mediaUrl: String = "",
    val durationSeconds: Int = 0,
    val fileName: String = "",
    val fileSize: Long = 0,
    val mimeType: String = "",
    val product: ApiProductShareDto? = null
)

@JsonClass(generateAdapter = true)
data class SendMessageResponseDto(
    val id: String = "",
    @FlexibleString val createdAt: String = "",
    val duplicate: Boolean = false
)

@JsonClass(generateAdapter = true)
data class ConversationCreateResponseDto(
    val conversationId: String = "",
    val otherUserId: String = "",
    val otherUserName: String = "",
    val otherUserAvatar: String = "",
    val otherUserOnline: Boolean = false
)

@JsonClass(generateAdapter = true)
data class CallHistoryDto(
    val id: String = "",
    val callType: String = "",
    val status: String = "",
    val durationSeconds: Int = 0,
    val startedAt: String = "",
    val endedAt: String = "",
    val otherName: String = "",
    val otherAvatar: String = ""
)

@JsonClass(generateAdapter = true)
data class InitiateCallRequestDto(
    val receiverId: String = "",
    val callType: String = "voice"
)

@JsonClass(generateAdapter = true)
data class InitiateCallResponseDto(
    val callId: String = "",
    val roomName: String = "",
    val startedAt: String = ""
)

// ── Typed social/call DTOs (replacing Map bodies; Moshi-safe) ──
@JsonClass(generateAdapter = true)
data class FollowRequestDto(
    @Json(name = "following_id") val followingId: String = "",
    @Json(name = "user_id") val userId: String = ""
)

@JsonClass(generateAdapter = true)
data class ReelCommentRequestDto(
    val text: String = "",
    val image_url: String = ""
)

@JsonClass(generateAdapter = true)
data class ReelLikeRequestDto(
    val liked: Boolean = true
)

@JsonClass(generateAdapter = true)
data class ReelLikeResponseDto(
    @Json(name = "likes_count") val likesCount: Int = 0,
    val liked: Boolean = true
)

@JsonClass(generateAdapter = true)
data class ServerCallDto(
    val id: Long = 0L,
    val channel: String = "",
    @Json(name = "call_type") val callType: String = "",
    val status: String = "",
    @Json(name = "caller_id") val callerId: String = "",
    @Json(name = "callee_id") val calleeId: String = "",
    // P0 FIX: server sends timestamptz STRING ("2026-09-05T..."), old Long crashed Moshi.
    // Accept both NUMBER and STRING via FlexibleString, parse lazily by callers.
    @FlexibleString @Json(name = "created_at") val createdAt: String = ""
)

@JsonClass(generateAdapter = true)
data class CallsHistoryEnvelopeDto(
    val calls: List<ServerCallDto> = emptyList(),
    val count: Int = 0
)

@JsonClass(generateAdapter = true)
data class InitiateCallEnvelopeDto(
    val call: ServerCallDto? = null
)

@JsonClass(generateAdapter = true)
data class EndCallRequestDto(
    val durationSeconds: Int = 0
)

@JsonClass(generateAdapter = true)
data class MediaUploadResponseDto(
    val cdn_url: String = ""
)
