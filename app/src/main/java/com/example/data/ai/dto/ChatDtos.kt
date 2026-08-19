package com.example.data.ai.dto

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
    val isRead: Boolean = false,
    val createdAt: String = "",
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
    val createdAt: String = ""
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

@JsonClass(generateAdapter = true)
data class EndCallRequestDto(
    val durationSeconds: Int = 0
)

@JsonClass(generateAdapter = true)
data class MediaUploadResponseDto(
    val cdn_url: String = ""
)
