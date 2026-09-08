package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.domain.Result
import com.example.core.security.SecureStorage
import com.example.core.security.StorageKeys
import com.example.data.ai.dto.MessageConversationDto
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
    private val secureStorage: SecureStorage,
    private val wsClient: ChatWebSocketClient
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

    private val _activeConversationId = MutableStateFlow(secureStorage.getStringSafe("active_conversation_id"))
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()
    private var messagesJob: Job? = null

    // P2 FIX: المعرف الحقيقي للمرسل في الرسائل المتفائلة — "me" الثابت كان
    // يكسر isRead/mark-as-read ومقارنة المرسل. العرض محايد (ChatScreen يقارن
    // مع otherUserId في الحالتين).
    private val myId: String
        get() = try { secureStorage.getStringSafe(SecureStorage.KEY_USER_ID).orEmpty() } catch (_: Exception) { "" }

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
                        val currentActiveId = _activeConversationId.value
                        _conversations.value = _conversations.value.map { conv ->
                            if (conv.id == event.conversationId) {
                                conv.copy(
                                    lastMessage = previewText,
                                    time = nowTime,
                                    unreadCount = if (event.conversationId == currentActiveId) conv.unreadCount else conv.unreadCount + 1
                                )
                            } else conv
                        }

                        // Only append to the currently open conversation
                        if (event.conversationId == currentActiveId) {
                            val current = _messages.value.toMutableList()
                            current.add(0, event.message)
                            _messages.value = current
                        }
                    }
                    is ChatWsEvent.Typing -> {
                        _typingUserId.value = if (event.isTyping) event.userId else null
                    }
                    is ChatWsEvent.ReadReceipt -> {
                        if (event.conversationId == _activeConversationId.value) {
                            _messages.value = _messages.value.map { msg ->
                                if (msg.senderId == event.userId) msg.copy(isRead = true) else msg
                            }
                        }
                    }
                    is ChatWsEvent.UserOnline -> { /* update UI */ }
                    is ChatWsEvent.UserOffline -> { /* update UI */ }
                    is ChatWsEvent.Connected -> _connectionState.value = true
                    is ChatWsEvent.Disconnected -> _connectionState.value = false
                    is ChatWsEvent.Error -> _error.value = event.message
                    is ChatWsEvent.Signal -> { /* handled by WebRTC screen */ }
                    is ChatWsEvent.AuthExpired -> {
                        _error.value = "Session expired, please login again"
                        _connectionState.value = false
                    }
                }
            }
        }
        if (!secureStorage.getStringSafe(SecureStorage.KEY_AUTH_TOKEN).isNullOrBlank()) {
            connectWebSocket()
        }
        // P0 FIX: ViewModel is created once at NavHost top — if user logs in AFTER
        // creation, init's token check already failed and WS never connects.
        // Poll token on each resume path: public reconnect entry for UI/login flows.
    }

    /** P0 FIX: safe to call from login success / onResume — connects only if token present and not already connected. */
    fun ensureConnected() {
        if (_connectionState.value) return
        if (!secureStorage.getStringSafe(SecureStorage.KEY_AUTH_TOKEN).isNullOrBlank()) {
            connectWebSocket()
        }
    }

    fun connectWebSocket() {
        // Senior fix: derive WS URL from BuildConfig.BASE_URL (supports ngrok/debug tunnels)
        val base = com.example.BuildConfig.BASE_URL.trimEnd('/')
        val wsBase = when {
            base.startsWith("https://") -> base.replaceFirst("https://", "wss://")
            base.startsWith("http://") -> base.replaceFirst("http://", "ws://")
            else -> "wss://api.ghassanstore.ma"
        }
        val wsUrl = "$wsBase/api/v1/ws/chat"
        // P0 FIX: connect(url) is app-scoped internally — no viewModelScope leak.
        wsClient.connect(wsUrl)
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
        messagesJob?.cancel()
        _isLoading.value = true
        _activeConversationId.value = conversationId
        secureStorage.putString("active_conversation_id", conversationId)
        messagesJob = viewModelScope.launch {
            try {
                // Reset unread badge when opening the conversation (WhatsApp behavior)
                messageRepository.markAsRead(conversationId)
                _conversations.value = _conversations.value.map {
                    if (it.id == conversationId) it.copy(unreadCount = 0) else it
                }
                messageRepository.syncMessagesFromServer(conversationId, 100)
                _isLoading.value = false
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
                            durationSeconds = msg.durationSeconds,
                            fileName = msg.fileName,
                            fileSize = msg.fileSize,
                            mimeType = msg.mimeType,
                            thumbnailUrl = msg.thumbnailUrl,
                            conversationSeq = msg.conversationSeq,
                            isRead = msg.isRead,
                            createdAt = SimpleDateFormat("HH:mm", Locale.getDefault()).format(msg.timestamp),
                            product = if (msg.productJson.isNotBlank()) {
                                try {
                                    val p = org.json.JSONObject(msg.productJson)
                                    ProductShareDto(
                                        id = p.optString("id", msg.id),
                                        title = p.optString("title", msg.messageText.removePrefix("Product: ")),
                                        price = p.optDouble("price", 0.0),
                                        currency = p.optString("currency", "MAD"),
                                        image = p.optString("image", msg.mediaUrl)
                                    )
                                } catch (_: Exception) { null }
                            } else if (msg.messageType == "product") {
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
                }
            } catch (e: Exception) {
                _error.value = e.message
            }
        }
    }

    fun sendTextMessage(conversationId: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(System.currentTimeMillis())

        // FIX sor3a realtime: optimistic append mora click (0ms), server WS
        // broadcast kaywsal l receiver f ms, w REST ack kayconfirmi.
        // 9bel kan UI kaytsna syncMessages(50) + fetchConversations (2 roundtrips)
        // 3ad yban message — dak ta2khir li glti.
        val tempId = "temp_${System.currentTimeMillis()}_${clean.hashCode()}"
        val optimistic = ChatMessageDto(
            id = tempId,
            senderId = myId.ifBlank { "me" },
            senderName = "أنا",
            senderAvatar = "",
            text = clean,
            messageType = "text",
            mediaUrl = "",
            durationSeconds = 0,
            fileName = "",
            fileSize = 0L,
            mimeType = "",
            thumbnailUrl = "",
            conversationSeq = 0L,
            isRead = false,
            createdAt = nowTime,
            product = null
        )
        _messages.value = listOf(optimistic) + _messages.value
        _conversations.value = _conversations.value.map { conv ->
            if (conv.id == conversationId) conv.copy(lastMessage = clean, time = nowTime) else conv
        }

        viewModelScope.launch {
            val result = messageRepository.sendMessage(conversationId, clean)
            if (result !is Result.Success) {
                // Rollback optimistic on failure bach UI yb9a s7i7.
                _messages.value = _messages.value.filterNot { it.id == tempId }
                _error.value = "تعذر إرسال الرسالة حالياً"
                return@launch
            }
            // Light reconcile only (1 call, bla fetchConversations t9il).
            // WS broadcast ghadi ywsl b canonical id; sync kayremplaci temp.
            try { messageRepository.syncMessagesFromServer(conversationId, 20) } catch (_: Exception) {}
        }
    }

    fun sendVoiceMessage(conversationId: String, mediaUrl: String, durationSeconds: Int) {
        val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(System.currentTimeMillis())
        val optimisticMsg = ChatMessageDto(
            id = "temp_${System.currentTimeMillis()}",
            senderId = myId,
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
            val uploaded = (messageRepository.uploadMedia(mediaUrl, "audio/mp4", privateMedia = true) as? Result.Success)?.data
            if (uploaded.isNullOrBlank()) {
                _messages.value = _messages.value.filterNot { it.id == optimisticMsg.id }
                _error.value = "فشل رفع الرسالة الصوتية"
                return@launch
            }
            val sent = messageRepository.sendVoiceMessage(conversationId, uploaded, durationSeconds)
            if (sent !is Result.Success) {
                _messages.value = _messages.value.filterNot { it.id == optimisticMsg.id }
                _error.value = "تعذر إرسال الرسالة حالياً"
                return@launch
            }
            // REST is authoritative; the server broadcasts the canonical message over WS.
            messageRepository.syncMessagesFromServer(conversationId, 50)
        }
    }

    fun sendFileMessage(conversationId: String, mediaUrl: String, fileName: String, fileSize: Long, mimeType: String) {
        val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(System.currentTimeMillis())
        val optimisticMsg = ChatMessageDto(
            id = "temp_${System.currentTimeMillis()}",
            senderId = myId,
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
            val uploaded = (messageRepository.uploadMedia(mediaUrl, mimeType, privateMedia = true) as? Result.Success)?.data
            if (uploaded.isNullOrBlank()) {
                _messages.value = _messages.value.filterNot { it.id == optimisticMsg.id }
                _error.value = "فشل رفع الملف"
                return@launch
            }
            val sent = messageRepository.sendFileMessage(conversationId, uploaded, fileName, fileSize, mimeType)
            if (sent !is Result.Success) {
                _messages.value = _messages.value.filterNot { it.id == optimisticMsg.id }
                _error.value = "تعذر إرسال الملف حالياً"
                return@launch
            }
            messageRepository.syncMessagesFromServer(conversationId, 50)
        }    }

    fun uploadMedia(fileUri: String, mimeType: String, privateMedia: Boolean = false, onUploaded: (String?) -> Unit) {
        viewModelScope.launch {
            val result = messageRepository.uploadMedia(fileUri, mimeType, privateMedia = privateMedia)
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
            val result = messageRepository.sendProductMessage(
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
            if (result !is Result.Success) {
                _error.value = "تعذر إرسال المنتج حالياً"
                return@launch
            }
            messageRepository.syncMessagesFromServer(conversationId, 50)
            fetchConversations()
        }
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
        messagesJob?.cancel()
        // P0 FIX: never disconnect() the app-singleton WS here — leaving the
        // Chat screen killed call signaling app-wide. Unsubscribe this screen
        // only; logout owns disconnect (ShopRepository.logout/wipeLocalData).
        _activeConversationId.value?.let { wsClient.unsubscribeFromConversation(it) }
        _activeConversationId.value = null
        secureStorage.putString("active_conversation_id", "")
    }
}
