package com.example.data.ai.dto
import com.example.data.websocket.ChatMessageDto
import com.example.data.websocket.LocationShareDto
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
    createdAt = createdAt.orEmpty(),
    product = product?.toProductShareDto(),
    location = location?.toLocationShareDto()
)
fun ApiProductShareDto.toProductShareDto() = ProductShareDto(
    id = id, title = title, price = price, currency = currency, image = image
)
fun ApiLocationShareDto.toLocationShareDto() = LocationShareDto(
    lat = lat, lng = lng, address = address, name = name
)
@JsonClass(generateAdapter = true)
data class ConversationResponseDto(
    val id: String = "",
    val name: String = "",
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
    // No @FlexibleString: Moshi's KSP codegen crashes on the qualifier with
    // this Kotlin/KSP version ($Proxy.value). The backend sends createdAt as
    // an Int64 epoch, which Moshi's plain String adapter already reads via
    // nextString() (it accepts NUMBER tokens).
    val createdAt: String? = null,
    val product: ApiProductShareDto? = null,
    val location: ApiLocationShareDto? = null
)
@JsonClass(generateAdapter = true)
data class ApiLocationShareDto(
    val lat: Double = 0.0,
    val lng: Double = 0.0,
    val address: String = "",
    val name: String = ""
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
    val hasMore: Boolean = false,
    // Backend cursor pagination (ConversationController): next_cursor points
    // at the oldest message of this page when more history exists.
    @Json(name = "next_cursor") val nextCursor: String? = null,
    @Json(name = "prev_cursor") val prevCursor: String? = null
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
    val product: ApiProductShareDto? = null,
    val location: ApiLocationShareDto? = null,
    @Json(name = "thumbnailUrl") val thumbnailUrl: String = ""
)
@JsonClass(generateAdapter = true)
data class SendMessageResponseDto(
    val id: String = "",
    // Plain String for the same reason as ApiMessageDto.createdAt above.
    val createdAt: String? = null,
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
    // Must match the C++ CallController field names.
    @Json(name = "callee_id") val calleeId: String = "",
    @Json(name = "call_type") val callType: String = "voice"
)
@JsonClass(generateAdapter = true)
data class InitiateCallResponseDto(
    val callId: String = "",
    val roomName: String = "",
    val startedAt: String = ""
)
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
    // No @FlexibleString here: combining a qualifier with @Json crashes
    // Moshi's KSP codegen ($Proxy.value), and created_at is always an ISO
    // string (or absent) from the backend anyway.
    @Json(name = "created_at") val createdAt: String? = null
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
// Direct to object storage.
//
// The backend signs a URL, the device uploads the bytes straight to the
// object store and the backend never sees them. That is the difference
// between a reel upload that costs the server 16 MB of memory and one that
// costs it a single JSON document.
@JsonClass(generateAdapter = true)
data class PresignMediaRequestDto(
    val type: String = "product",
    val kind: String = "product",
    @Json(name = "content_type") val contentType: String = "",
    @Json(name = "size_bytes") val sizeBytes: Long = 0L
)
@JsonClass(generateAdapter = true)
data class PresignMediaResponseDto(
    @Json(name = "upload_url") val uploadUrl: String = "",
    @Json(name = "object_key") val objectKey: String = "",
    @Json(name = "public_url") val publicUrl: String = "",
    @Json(name = "content_type") val contentType: String = "",
    val method: String = "PUT",
    @Json(name = "expires_in") val expiresIn: Int = 0,
    @Json(name = "max_bytes") val maxBytes: Long = 0L
)
@JsonClass(generateAdapter = true)
data class CompleteMediaRequestDto(
    @Json(name = "object_key") val objectKey: String = "",
    @Json(name = "size_bytes") val sizeBytes: Long = 0L
)
@JsonClass(generateAdapter = true)
data class CompleteMediaResponseDto(
    @Json(name = "cdn_url") val cdnUrl: String = "",
    val url: String = "",
    @Json(name = "object_key") val objectKey: String = "",
    @Json(name = "byte_size") val byteSize: Long = 0L
)
