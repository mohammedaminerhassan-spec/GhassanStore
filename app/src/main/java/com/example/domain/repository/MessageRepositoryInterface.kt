package com.example.domain.repository
import com.example.core.domain.Result
import com.example.data.ai.dto.MessageConversationDto
import kotlinx.coroutines.flow.Flow
data class ProductShare(
    val productId: String,
    val title: String,
    val price: Double,
    val currency: String,
    val imageUri: String,
    val merchantId: String
)
interface MessageRepositoryInterface {
    suspend fun getConversations(): Result<List<MessageConversationDto>>
    suspend fun sendMessage(conversationId: String, message: String, idempotencyKey: String? = null): Result<Unit>
    suspend fun sendProductMessage(conversationId: String, product: ProductShare, idempotencyKey: String? = null): Result<Unit>
    suspend fun sendVoiceMessage(conversationId: String, mediaUrl: String, durationSeconds: Int, idempotencyKey: String? = null): Result<Unit>
suspend fun sendLocationMessage(conversationId: String, lat: Double, lng: Double, address: String, name: String, idempotencyKey: String? = null): Result<Unit>
    suspend fun sendFileMessage(conversationId: String, mediaUrl: String, fileName: String, fileSize: Long, mimeType: String, idempotencyKey: String? = null): Result<Unit>
    suspend fun markAsRead(conversationId: String): Result<Unit>
    /** Success(true) = newly inserted; Success(false) = duplicate delivery already stored. */
    suspend fun saveIncomingMessage(conversationId: String, message: com.example.data.websocket.ChatMessageDto): Result<Boolean>
    fun getConversation(conversationId: String): Flow<MessageConversationDto?>
    fun getMessages(conversationId: String): Flow<List<com.example.data.database.MessageEntity>>
    suspend fun syncMessagesFromServer(conversationId: String, limit: Int = 100): Boolean
    suspend fun loadOlderMessages(conversationId: String, limit: Int = 100): Int
    fun widenRecentWindow()
    suspend fun uploadMedia(fileUri: String, mimeType: String, privateMedia: Boolean = false): Result<String?>
}
