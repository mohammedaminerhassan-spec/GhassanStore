package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.domain.Result
import com.example.core.security.SecureStorage
import com.example.data.ai.dto.MessageConversationDto
import com.example.data.ai.remote.AiApiClient
import com.example.data.websocket.ChatMessageDto
import com.example.data.websocket.ChatWebSocketClient
import com.example.data.websocket.ChatWsEvent
import com.example.data.websocket.ProductShareDto
import com.example.domain.repository.MessageRepositoryInterface
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale
import javax.inject.Inject

data class ConversationUiModel(
    val id: String,
    val name: String,
    val otherUserId: String = "",
    val otherUserAvatar: String = "",
    val otherUserOnline: Boolean = false,
    val lastMessage: String = "",
    val time: String = "",
    val unreadCount: Int = 0
)

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val messageRepository: MessageRepositoryInterface,
    private val secureStorage: SecureStorage
) : ViewModel() {

    private val _conversations = MutableStateFlow<List<ConversationUiModel>>(emptyList())
    val conversations: StateFlow<List<ConversationUiModel>> = _conversations.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMessageDto>>(emptyList())
    val messages: StateFlow<List<ChatMessageDto>> = _messages.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _typingUserId = MutableStateFlow<String?>(null)
    val typingUserId: StateFlow<String?> = _typingUserId.asStateFlow()

    private val _connectionState = MutableStateFlow(false)
    val connectionState: StateFlow<Boolean> = _connectionState.asStateFlow()

    private var activeConversationId: String? = null
    private var messagesJob: Job? = null

    val wsClient = ChatWebSocketClient(secureStorage)

    init {
        viewModelScope.launch {
            wsClient.events.collect { event ->
                when (event) {
                    is ChatWsEvent.NewMessage -> {
                        // Persist incoming message (Room) so it survives restarts
                        messageRepository.saveIncomingMessage(event.conversationId, event.message)

                        // Update the WhatsApp-style conversation preview
                        val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(System.currentTimeMillis())
                        val previewText = event.message.text.ifBlank { "📎 مرفق" }
                        _conversations.value = _conversations.value.map { conv ->
                            if (conv.id == event.conversationId) {
                                conv.copy(
                                    lastMessage = previewText,
                                    time = nowTime,
                                    unreadCount = if (event.conversationId == activeConversationId) conv.unreadCount else conv.unreadCount + 1
                                )
                            } else conv
                        }

                        // Only append to the currently open conversation
                        if (event.conversationId == activeConversationId) {
                            val current = _messages.value.toMutableList()
                            current.add(0, event.message)
                            _messages.value = current
                        }
                    }
                    is ChatWsEvent.Typing -> {
                        _typingUserId.value = if (event.isTyping) event.userId else null
                    }
                    is ChatWsEvent.ReadReceipt -> {
                        val updated = _messages.value.map {
                            if (it.senderId != event.userId) it.copy(isRead = true) else it
                        }
                        _messages.value = updated
                    }
                    is ChatWsEvent.UserOnline -> { /* update UI */ }
                    is ChatWsEvent.UserOffline -> { /* update UI */ }
                    is ChatWsEvent.Connected -> _connectionState.value = true
                    is ChatWsEvent.Disconnected -> _connectionState.value = false
                    is ChatWsEvent.Error -> _error.value = event.message
                    is ChatWsEvent.Signal -> { /* handled by WebRTC screen */ }
                }
            }
        }
        connectWebSocket()
    }

    fun connectWebSocket() {
        val base = com.example.BuildConfig.BASE_URL.trimEnd('/')
        val wsUrl = base.replace("https://", "wss://").replace("http://", "ws://") + "/api/v1/ws/chat"
        wsClient.connect(wsUrl, viewModelScope)
    }

    fun fetchConversations() {
        _isLoading.value = true
        viewModelScope.launch {
            try {
                val result = messageRepository.getConversations()
                if (result is Result.Success) {
                    _conversations.value = result.data.map { dto ->
                        ConversationUiModel(
                            id = dto.id,
                            name = dto.name,
                            otherUserId = if (dto.otherUserId.isEmpty()) dto.id else dto.otherUserId,
                            otherUserAvatar = dto.otherUserAvatar,
                            otherUserOnline = dto.isOnline,
                            lastMessage = dto.lastMessage,
                            time = dto.time,
                            unreadCount = dto.unreadCount
                        )
                    }
                }
            } catch (e: Exception) {
                _error.value = e.message
            }
            _isLoading.value = false
        }
    }

    fun fetchMessages(conversationId: String, limit: Int = 50) {
        _isLoading.value = true
        activeConversationId = conversationId
        // One collector at a time: switching chats cancels the previous one.
        messagesJob?.cancel()
        messagesJob = viewModelScope.launch {
            try {
                // Reset unread badge when opening the conversation (WhatsApp behavior)
                messageRepository.markAsRead(conversationId)
                _conversations.value = _conversations.value.map {
                    if (it.id == conversationId) it.copy(unreadCount = 0) else it
                }
                _messages.value = emptyList()
                messageRepository.getMessages(conversationId).collect { msgs ->
                    _messages.value = msgs.sortedByDescending { it.timestamp }.map { msg ->
                        com.example.data.websocket.ChatMessageDto(
                            id = msg.id,
                            senderId = msg.senderId,
                            senderName = "User",
                            senderAvatar = "",
                            text = msg.messageText,
                            messageType = msg.messageType,
                            mediaUrl = msg.mediaUrl,
                            durationSeconds = 0,
                            fileName = "",
                            fileSize = 0,
                            mimeType = "",
                            thumbnailUrl = "",
isRead = msg.isRead,
                        createdAt = SimpleDateFormat("HH:mm", Locale.getDefault()).format(msg.timestamp),
                        product = if (msg.messageType == "product") {
                            ProductShareDto(
                                id = msg.id,
                                title = msg.messageText.removePrefix("Product: "),
                                price = 0.0,
                                currency = "MAD",
                                image = msg.mediaUrl
                            )
                        } else null
                    )
                    }
                    _isLoading.value = false
                }
            } catch (e: Exception) {
                _error.value = e.message
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun sendTextMessage(conversationId: String, text: String) {
        val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(System.currentTimeMillis())

        // Update local conversation preview list immediately (WhatsApp style)
        val updatedConvs = _conversations.value.map { conv ->
            if (conv.id == conversationId) {
                conv.copy(lastMessage = text, time = nowTime)
            } else conv
        }
        _conversations.value = updatedConvs

        viewModelScope.launch {
            messageRepository.sendMessage(conversationId, text)
            fetchConversations()
        }
    }

    fun sendVoiceMessage(conversationId: String, mediaUrl: String, durationSeconds: Int) {
        val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(System.currentTimeMillis())
        val optimisticMsg = ChatMessageDto(
            id = "temp_${System.currentTimeMillis()}",
            senderId = "me",
            senderName = "أنا",
            senderAvatar = "",
            text = "🎤 رسالة صوتية",
            messageType = "voice",
            mediaUrl = mediaUrl,
            durationSeconds = durationSeconds,
            fileName = "",
            fileSize = 0,
            mimeType = "audio/mp4",
            thumbnailUrl = "",
            isRead = false,
            createdAt = nowTime,
            product = null
        )
        _messages.value = listOf(optimisticMsg) + _messages.value
        viewModelScope.launch {
            messageRepository.saveIncomingMessage(conversationId, optimisticMsg.copy(senderId = secureStorage.getString("logged_in_email") ?: "me"))
        }
        wsClient.sendVoiceMessage(conversationId, mediaUrl, durationSeconds)
        // Also persist via HTTP fallback (PostgreSQL)
        viewModelScope.launch {
            try { messageRepository.uploadMedia(mediaUrl, "audio/mp4") } catch (_: Exception) {}
        }
    }

    fun sendFileMessage(conversationId: String, mediaUrl: String, fileName: String, fileSize: Long, mimeType: String) {
        val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(System.currentTimeMillis())
        val optimisticMsg = ChatMessageDto(
            id = "temp_${System.currentTimeMillis()}",
            senderId = "me",
            senderName = "أنا",
            senderAvatar = "",
            text = "📁 $fileName",
            messageType = "file",
            mediaUrl = mediaUrl,
            durationSeconds = 0,
            fileName = fileName,
            fileSize = fileSize,
            mimeType = mimeType,
            thumbnailUrl = "",
            isRead = false,
            createdAt = nowTime,
            product = null
        )
        _messages.value = listOf(optimisticMsg) + _messages.value
        viewModelScope.launch {
            messageRepository.saveIncomingMessage(conversationId, optimisticMsg.copy(senderId = secureStorage.getString("logged_in_email") ?: "me"))
        }
        wsClient.sendFileMessage(conversationId, mediaUrl, fileName, fileSize, mimeType)
    }

    fun uploadMedia(fileUri: String, mimeType: String, onUploaded: (String?) -> Unit) {
        viewModelScope.launch {
            val result = messageRepository.uploadMedia(fileUri, mimeType)
            if (result is Result.Success) {
                onUploaded(result.data)
            } else {
                onUploaded(null)
            }
        }
    }

    fun sendProductMessage(conversationId: String, product: ProductShareDto) {
        val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(System.currentTimeMillis())
        val previewText = "🛍️ ${product.title}"
        _conversations.value = _conversations.value.map { conv ->
            if (conv.id == conversationId) conv.copy(lastMessage = previewText, time = nowTime) else conv
        }
        viewModelScope.launch {
            messageRepository.sendProductMessage(
                conversationId,
                com.example.domain.repository.ProductShare(
                    productId = product.id,
                    title = product.title,
                    price = product.price,
                    currency = product.currency,
                    imageUri = product.image,
                    merchantId = ""
                )
            )
        }
        wsClient.sendProductMessage(conversationId, product)
    }

    fun sendTyping(conversationId: String, isTyping: Boolean) {
        wsClient.sendTyping(conversationId, isTyping)
    }

    fun markAsRead(conversationId: String) {
        wsClient.sendMarkRead(conversationId)
    }

    fun clearError() { _error.value = null }

    override fun onCleared() {
        super.onCleared()
        wsClient.disconnect()
    }
}
