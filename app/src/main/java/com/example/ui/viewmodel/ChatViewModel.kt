package com.example.ui.viewmodel
import android.os.SystemClock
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
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale
import javax.inject.Inject
data class ShareRecipientUiModel(
    val userId: String,
    val conversationId: String?,
    val name: String,
    val avatar: String
)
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
    // MessageRepositoryInterface deleted by F: all messaging ops go through
    // the concrete ShopRepository delegations (MessagingStore), whose send
    // methods return Boolean and uploadMedia returns String?.
    private val secureStorage: SecureStorage,
    private val wsClient: ChatWebSocketClient,
    private val shopRepository: com.example.data.repository.ShopRepository
) : ViewModel() {
    private val _conversations = MutableStateFlow<List<ConversationUiModel>>(emptyList())
    val conversations: StateFlow<List<ConversationUiModel>> = _conversations.asStateFlow()
    /**
     * Share-sheet recipients derived here (conversations first, then known
     * merchants not already present) instead of in composition. The modal
     * only applies the name filter on top of this list.
     */
    val shareRecipients: StateFlow<List<ShareRecipientUiModel>> = combine(
        _conversations,
        shopRepository.getAllMerchants(),
        shopRepository.currentUser
    ) { convs, merchants, me ->
        val map = LinkedHashMap<String, ShareRecipientUiModel>()
        convs.forEach { conv ->
            val uid = conv.otherUserId
            if (uid.isNotBlank() && uid != me?.id) {
                map[uid] = ShareRecipientUiModel(
                    userId = uid,
                    conversationId = conv.id,
                    name = conv.name.ifBlank { "مستخدم" },
                    avatar = com.example.core.util.MediaUtils.resolveMediaUrl(conv.otherUserAvatar)
                )
            }
        }
        merchants.forEach { m ->
            if (m.id.isNotBlank() && m.id != me?.id && !map.containsKey(m.id)) {
                map[m.id] = ShareRecipientUiModel(
                    userId = m.id,
                    conversationId = null,
                    name = m.name.ifBlank { "تاجر" },
                    avatar = com.example.core.util.MediaUtils.resolveMediaUrl(m.avatarUri)
                )
            }
        }
        map.values.toList()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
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
    private var typingClearJob: Job? = null
    // myId snapshotted ONCE per session change (was: a SecureStorage read on
    // every access — per message row in mapping paths). Seeded from storage
    // at construction, then kept fresh by collecting the session currentUser
    // flow in init (SessionState is the single source of truth).
    @Volatile private var cachedMyId: String = try {
        secureStorage.getStringSafe(SecureStorage.KEY_USER_ID).orEmpty()
    } catch (_: Exception) { "" }
    private val myId: String get() = cachedMyId
    val currentUserId: String get() = myId
    // clientKey (idempotency key) -> optimistic tempId, so Room echoes can be
    // matched to their pending bubble by KEY, not by text equality.
    private val pendingKeyToTempId = java.util.concurrent.ConcurrentHashMap<String, String>()
    private fun registerPendingKey(tempId: String, conversationId: String) {
        pendingKeyToTempId[idempotencyKeyFor(conversationId, tempId)] = tempId
    }
    private fun tempKey(tempId: String): String? =
        pendingKeyToTempId.entries.firstOrNull { it.value == tempId }?.key
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private fun formatTime(millis: Long): String =
        synchronized(timeFmt) { timeFmt.format(millis) }
    // The backend sends epoch-ms as a string; a cached/legacy value may already
    // be a display string, which is returned untouched.
    private fun formatConversationTime(raw: String): String {
        val value = raw.toLongOrNull() ?: return raw
        val millis = if (value < 100_000_000_000L) value * 1000L else value
        return formatTime(millis)
    }
    private fun otherName(senderId: String): String =
        if (senderId == myId) "أنا" else "—"
    private suspend fun handleNewMessage(event: ChatWsEvent.NewMessage) {
        var inserted = false
        try {
            inserted = shopRepository.saveIncomingMessage(event.conversationId, event.message)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e(
                "ChatVM",
                "saveIncomingMessage threw for ${event.conversationId}",
                e
            )
            _error.value = "تعذر حفظ الرسالة الواردة"
        }
        // Duplicate WS delivery (already stored atomically by
        // ChatInboxPersister): Room state is correct, so skip
        // the in-memory prepend/unread bump entirely.
        if (!inserted) return
        val nowTime = formatTime(System.currentTimeMillis())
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
        if (event.conversationId == currentActiveId) {
            val current = _messages.value.toMutableList()
            current.removeAll {
                it.id.startsWith("temp_") &&
                    it.text == event.message.text &&
                    it.senderId == event.message.senderId
            }
            current.add(0, event.message)
            _messages.value = current
        }
    }
    // wsClient.onReconnected is a single mutable callback. Dispatch through one
    // stable lambda so more than one subscriber can react to a reconnect, and
    // clear it only if it is still ours (the client could be shared/reassigned).
    private val reconnectedSubscribers = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private val reconnectedDispatcher: () -> Unit = {
        reconnectedSubscribers.toList().forEach { subscriber ->
            try {
                subscriber()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // One failing subscriber must not block the others.
            }
        }
    }
    private fun addReconnectedSubscriber(subscriber: () -> Unit) {
        reconnectedSubscribers.add(subscriber)
        wsClient.onReconnected = reconnectedDispatcher
    }
    init {
        viewModelScope.launch {
            shopRepository.currentUser.collect { user ->
                cachedMyId = user?.id.orEmpty()
            }
        }
        addReconnectedSubscriber {
            val active = _activeConversationId.value
            // Stored as "" by leaveConversation/onCleared: an empty id is not
            // an active conversation and must not trigger a message sync.
            if (!active.isNullOrBlank()) {
                viewModelScope.launch {
                    try {
                        shopRepository.syncMessagesFromServer(active, 50)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }
            }
        }
        // G-19 split flows: NewMessage arrives ONLY on messageEvents (the
        // `events` flow no longer carries it). Collect both flows here.
        viewModelScope.launch {
            wsClient.messageEvents.collect { event -> handleNewMessage(event) }
        }
        viewModelScope.launch {
            wsClient.events.collect { event ->
                when (event) {
                    is ChatWsEvent.Typing -> {
                        // Only the active conversation + the other user may
                        // drive the header indicator (was: any conversation).
                        val isRelevant = event.conversationId == _activeConversationId.value &&
                            event.userId.isNotBlank() && event.userId != myId
                        if (!isRelevant) {
                            // Stale typing from another conversation must not
                            // keep the indicator alive in this one.
                        } else if (event.isTyping) {
                            _typingUserId.value = event.userId
                            typingClearJob?.cancel()
                            val typingUser = event.userId
                            typingClearJob = viewModelScope.launch {
                                kotlinx.coroutines.delay(6000)
                                if (_typingUserId.value == typingUser) _typingUserId.value = null
                            }
                        } else {
                            if (_typingUserId.value == event.userId) {
                                typingClearJob?.cancel()
                                _typingUserId.value = null
                            }
                        }
                    }
                    is ChatWsEvent.ReadReceipt -> {
                        if (event.conversationId == _activeConversationId.value) {
                            _messages.value = _messages.value.map { msg ->
                                if (msg.senderId == myId) msg.copy(isRead = true) else msg
                            }
                        }
                    }
                    is ChatWsEvent.UserOnline -> {
                        _conversations.value = _conversations.value.map { conv ->
                            if (conv.otherUserId == event.userId) conv.copy(otherUserOnline = true) else conv
                        }
                    }
                    is ChatWsEvent.UserOffline -> {
                        _conversations.value = _conversations.value.map { conv ->
                            if (conv.otherUserId == event.userId) conv.copy(otherUserOnline = false) else conv
                        }
                    }
                    is ChatWsEvent.Connected -> _connectionState.value = true
                    is ChatWsEvent.Disconnected -> _connectionState.value = false
                    is ChatWsEvent.Error -> _error.value = event.message
                    is ChatWsEvent.Signal -> { }
                    // NewMessage arrives on messageEvents (collected above).
                    is ChatWsEvent.NewMessage -> { }
                    // AuthExpired intentionally unhandled here: token refresh
                    // on WS auth failure is owned SOLELY by
                    // ChatInboxPersister (it refreshes with the failed token
                    // and no-ops when already rotated). The VM must not
                    // refresh — a second refresher raced rotation.
                    is ChatWsEvent.AuthExpired -> { }
                }
            }
        }
        if (!secureStorage.getStringSafe(SecureStorage.KEY_AUTH_TOKEN).isNullOrBlank()) {
            connectWebSocket()
        }
    }
    fun subscribe(conversationId: String) {
        try { wsClient.subscribeToConversation(conversationId) } catch (_: Exception) {}
    }
    private fun isRemoteUrl(u: String) =
        u.startsWith("http://") || u.startsWith("https://")
    fun ensureConnected() {
        if (_connectionState.value) return
        if (!secureStorage.getStringSafe(SecureStorage.KEY_AUTH_TOKEN).isNullOrBlank()) {
            connectWebSocket()
        }
    }
    fun connectWebSocket() {
        val base = com.example.BuildConfig.BASE_URL.trimEnd('/')
        val wsBase = when {
            base.startsWith("https://") -> base.replaceFirst("https://", "wss://")
            base.startsWith("http://") -> base.replaceFirst("http://", "ws://")
            else -> "wss://api.ghassanstore.ma"
        }
        val wsUrl = "$wsBase/api/v1/ws/chat"
        wsClient.connect(wsUrl)
    }
    fun fetchConversations() {
        _isLoading.value = true
        viewModelScope.launch {
            try {
                val result = shopRepository.getConversations()
                if (result is Result.Success) {
                    _conversations.value = result.data.map { dto ->
                        ConversationUiModel(
                            id = dto.id,
                            name = dto.name,
                            otherUserId = if (dto.otherUserId.isEmpty()) dto.id else dto.otherUserId,
                            otherUserAvatar = dto.otherUserAvatar,
                            otherUserOnline = dto.isOnline,
                            lastMessage = dto.lastMessage,
                            time = formatConversationTime(dto.time),
                            unreadCount = dto.unreadCount
                        )
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // A cancelled coroutine is not an error. Swallowing it here
                // produced the raw coroutine label on screen ("c2 was
                // cancelled") and broke structured concurrency.
                throw e
            } catch (e: Exception) {
                _error.value = "تعذر تحميل المحادثات. تحقق من الاتصال وحاول من جديد."
            }
            _isLoading.value = false
        }
    }
    fun fetchMessages(conversationId: String, limit: Int = 50) {
        messagesJob?.cancel()
        val previous = _activeConversationId.value
        if (previous != null && previous != conversationId) {
            wsClient.unsubscribeFromConversation(previous)
        }
        _isLoading.value = true
        _activeConversationId.value = conversationId
        secureStorage.putString("active_conversation_id", conversationId)
        messagesJob = viewModelScope.launch {
            try {
                shopRepository.markConversationAsRead(conversationId)
                _conversations.value = _conversations.value.map {
                    if (it.id == conversationId) it.copy(unreadCount = 0) else it
                }
                shopRepository.syncMessagesFromServer(conversationId, 100)
                _isLoading.value = false
                shopRepository.getMessages(conversationId).collect { msgs ->
                    // Snapshot myId once (SecureStorage read) instead of per
                    // row, and sort/map/JSON-parse OFF the main thread:
                    // Room re-emits the whole list on every insert.
                    val resolvedMyId = myId
                    val fresh = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        msgs.sortedByDescending { it.timestamp }.map { msg ->
                        com.example.data.websocket.ChatMessageDto(
                            id = msg.id,
                            senderId = msg.senderId,
                            senderName = if (msg.senderId == resolvedMyId) "أنا" else "—",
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
                            createdAt = formatTime(msg.timestamp),
                            isMine = msg.senderId == resolvedMyId,
                            product = if (msg.productJson.isNotBlank()) {
                                try {
                                    val p = org.json.JSONObject(msg.productJson)
                                    ProductShareDto(
                                        id = p.optString("id", msg.id),
                                        title = p.optString("title", msg.messageText.removePrefix("Product: ")),
                                        price = p.optDouble("price", 0.0),
                                        currency = p.optString("currency", "MAD"),
                                        image = com.example.core.util.MediaUtils.resolveMediaUrl(p.optString("image", msg.mediaUrl))
                                    )
                                } catch (_: Exception) { null }
                            } else if (msg.messageType == "product") {
                                ProductShareDto(
                                    id = msg.id,
                                    title = msg.messageText.removePrefix("Product: "),
                                    price = 0.0,
                                    currency = "MAD",
                                    image = com.example.core.util.MediaUtils.resolveMediaUrl(msg.mediaUrl)
                                )
                            } else null,
                            location = if (msg.productJson.isNotBlank()) {
                                try {
                                    val p = org.json.JSONObject(msg.productJson)
                                    if (p.has("lat") || p.has("latitude")) {
                                        com.example.data.websocket.LocationShareDto(
                                            lat = p.optDouble("lat", p.optDouble("latitude", 0.0)),
                                            lng = p.optDouble("lng", p.optDouble("longitude", 0.0)),
                                            address = p.optString("address", ""),
                                            name = p.optString("name", "")
                                        )
                                    } else null
                                } catch (_: Exception) { null }
                            } else null
                        )
                        }
                    }
                    // Dedupe pending bubbles by idempotency KEY (entities carry
                    // it; text equality both over-drops identical texts sent
                    // twice and under-drops edited echoes). Text match remains
                    // only as a fallback for temps with no registered key.
                    val freshKeys = msgs.mapNotNull { it.idempotencyKey.takeIf { k -> k.isNotBlank() } }.toSet()
                    val pending = _messages.value.filter { tmp ->
                        if (!tmp.id.startsWith("temp_")) {
                            false
                        } else {
                            val key = tempKey(tmp.id)
                            if (key != null) {
                                val matched = key in freshKeys
                                if (matched) pendingKeyToTempId.remove(key)
                                !matched
                            } else {
                                fresh.none { f ->
                                    f.text == tmp.text && f.senderId == tmp.senderId && f.messageType == tmp.messageType && f.mediaUrl == tmp.mediaUrl
                                }
                            }
                        }
                    }
                    _messages.value = pending + fresh
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Never surface the raw exception message: it can be an
                // internal coroutine label ("<name> was cancelled") that
                // means nothing to the user.
                _error.value = "تعذر تحميل الرسائل. تحقق من الاتصال وحاول من جديد."
            }
        }
    }
    // No in-memory key map: keys are derived deterministically below.
    /**
     * Mint ONE idempotency key per logical send and reuse it across retries.
     * MessagingStore previously generated a fresh UUID per attempt, so the
     * server's ON CONFLICT (conversation_id, sender_id, idempotency_key) dedupe
     * could never fire: a response lost to a network switch or process death
     * produced a duplicate message in the database on retry.
     */
    private fun idempotencyKeyFor(conversationId: String, tempId: String): String =
        // Deterministic per logical (optimistic) message: every retry of the
        // same tempId derives the identical key without process-local state,
        // so a ViewModel recreation mid-retry still dedupes server-side.
        // (Process death discards the optimistic message itself; retyping is
        // a new logical send by definition.)
        java.util.UUID.nameUUIDFromBytes("$conversationId:$tempId".toByteArray(Charsets.UTF_8)).toString()
    private fun clearIdempotencyKey(conversationId: String, tempId: String) {
        // Deterministic keys need no cleanup; kept for call-site symmetry.
    }
    fun sendTextMessage(conversationId: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val nowTime = formatTime(System.currentTimeMillis())
        val tempId = "temp_${java.util.UUID.randomUUID()}"
        val optimistic = ChatMessageDto(
            id = tempId,
            senderId = myId.ifBlank { "me" },
            isMine = true,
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
        registerPendingKey(tempId, conversationId)
        _conversations.value = _conversations.value.map { conv ->
            if (conv.id == conversationId) conv.copy(lastMessage = clean, time = nowTime) else conv
        }
        viewModelScope.launch {
            val idem = idempotencyKeyFor(conversationId, tempId)
            val sentOk = shopRepository.sendMessage(conversationId, clean, idem)
            if (!sentOk) {
                _messages.value = _messages.value.filterNot { it.id == tempId }
                // Keep the key: a retry of this same send must still de-dupe.
                _error.value = "تعذر إرسال الرسالة حالياً"
                return@launch
            }
            clearIdempotencyKey(conversationId, tempId)
            try { shopRepository.syncMessagesFromServer(conversationId, 20) } catch (_: Exception) {}
        }
    }
    /**
     * Suspending send used by one-shot callers (share sheet, workers) that
     * need to know whether the message was actually accepted by the server.
     * The fire-and-forget variants above only expose failures through _error.
     */
    suspend fun sendTextMessageAwait(conversationId: String, text: String, idempotencyKey: String = java.util.UUID.randomUUID().toString()): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val idem = idempotencyKey
        val sentOk = shopRepository.sendMessage(conversationId, clean, idem)
        if (sentOk) {
            try { shopRepository.syncMessagesFromServer(conversationId, 20) } catch (_: Exception) {}
        }
        return sentOk
    }
    suspend fun sendProductMessageAwait(conversationId: String, product: ProductShareDto, idempotencyKey: String = java.util.UUID.randomUUID().toString()): Boolean {
        val sentOk = shopRepository.sendProductMessage(
            conversationId,
            com.example.domain.repository.ProductShare(
                productId = product.id,
                title = product.title,
                price = product.price,
                currency = product.currency,
                imageUri = product.image,
                merchantId = ""
            ),
            idempotencyKey
        )
        if (sentOk) {
            try { shopRepository.syncMessagesFromServer(conversationId, 20) } catch (_: Exception) {}
        }
        return sentOk
    }
    fun sendVoiceMessage(conversationId: String, mediaUrl: String, durationSeconds: Int) {
        val nowTime = formatTime(System.currentTimeMillis())
        val optimisticMsg = ChatMessageDto(
            id = "temp_${java.util.UUID.randomUUID()}",
            senderId = myId,
            isMine = true,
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
        registerPendingKey(optimisticMsg.id, conversationId)
        viewModelScope.launch {
            val uploaded = if (isRemoteUrl(mediaUrl)) mediaUrl
                else shopRepository.uploadMedia(mediaUrl, "audio/mp4", privateMedia = true)
            if (uploaded.isNullOrBlank()) {
                _messages.value = _messages.value.filterNot { it.id == optimisticMsg.id }
                _error.value = "فشل رفع الرسالة الصوتية"
                return@launch
            }
            val sent = shopRepository.sendVoiceMessage(conversationId, uploaded, durationSeconds, idempotencyKeyFor(conversationId, optimisticMsg.id))
            if (!sent) {
                _messages.value = _messages.value.filterNot { it.id == optimisticMsg.id }
                _error.value = "تعذر إرسال الرسالة حالياً"
                return@launch
            }
            try { shopRepository.syncMessagesFromServer(conversationId, 50) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
        }
    }
    fun sendFileMessage(conversationId: String, mediaUrl: String, fileName: String, fileSize: Long, mimeType: String) {
        val nowTime = formatTime(System.currentTimeMillis())
        val optimisticMsg = ChatMessageDto(
            id = "temp_${java.util.UUID.randomUUID()}",
            senderId = myId,
            isMine = true,
            senderName = "أنا",
            senderAvatar = "",
            text = "📎 $fileName",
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
        registerPendingKey(optimisticMsg.id, conversationId)
        viewModelScope.launch {
            val uploaded = if (isRemoteUrl(mediaUrl)) mediaUrl
                else shopRepository.uploadMedia(mediaUrl, mimeType, privateMedia = true)
            if (uploaded.isNullOrBlank()) {
                _messages.value = _messages.value.filterNot { it.id == optimisticMsg.id }
                _error.value = "فشل رفع الملف"
                return@launch
            }
            val sent = shopRepository.sendFileMessage(conversationId, uploaded, fileName, fileSize, mimeType, idempotencyKeyFor(conversationId, optimisticMsg.id))
            if (!sent) {
                _messages.value = _messages.value.filterNot { it.id == optimisticMsg.id }
                _error.value = "تعذر إرسال الملف حالياً"
                return@launch
            }
            try { shopRepository.syncMessagesFromServer(conversationId, 50) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
        } }
    fun uploadMedia(fileUri: String, mimeType: String, privateMedia: Boolean = false, onUploaded: (String?) -> Unit) {
        viewModelScope.launch {
            onUploaded(shopRepository.uploadMedia(fileUri, mimeType, privateMedia = privateMedia))
        }
    }
    fun sendProductMessage(conversationId: String, product: ProductShareDto) {
        val nowTime = formatTime(System.currentTimeMillis())
        val previewText = "📦 ${product.title}"
        val tempId = "temp_${java.util.UUID.randomUUID()}"
        val optimistic = ChatMessageDto(
            id = tempId,
            senderId = myId.ifBlank { "me" },
            isMine = true,
            senderName = "أنا",
            senderAvatar = "",
            text = previewText,
            messageType = "product",
            mediaUrl = product.image,
            durationSeconds = 0,
            fileName = "",
            fileSize = 0L,
            mimeType = "",
            thumbnailUrl = "",
            conversationSeq = 0L,
            isRead = false,
            createdAt = nowTime,
            product = product
        )
        _messages.value = listOf(optimistic) + _messages.value
        registerPendingKey(tempId, conversationId)
        _conversations.value = _conversations.value.map { conv ->
            if (conv.id == conversationId) conv.copy(lastMessage = previewText, time = nowTime) else conv
        }
        viewModelScope.launch {
            val sentOk = shopRepository.sendProductMessage(
                conversationId,
                com.example.domain.repository.ProductShare(
                    productId = product.id,
                    title = product.title,
                    price = product.price,
                    currency = product.currency,
                    imageUri = product.image,
                    merchantId = ""
                ),
                idempotencyKeyFor(conversationId, tempId)
            )
            if (!sentOk) {
                _messages.value = _messages.value.filterNot { it.id == tempId }
                _error.value = "تعذر إرسال المنتج حالياً"
                return@launch
            }
            try { shopRepository.syncMessagesFromServer(conversationId, 20) } catch (_: Exception) {}
        }
    }
    fun sendLocationMessage(conversationId: String, lat: Double, lng: Double, address: String, name: String) {
        val nowTime = formatTime(System.currentTimeMillis())
        val previewText = name.ifBlank { address }.ifBlank { "📍" }
        val tempId = "temp_${java.util.UUID.randomUUID()}"
        val optimistic = ChatMessageDto(
            id = tempId,
            senderId = myId.ifBlank { "me" },
            isMine = true,
            senderName = "أنا",
            senderAvatar = "",
            text = previewText,
            messageType = "location",
            mediaUrl = "",
            durationSeconds = 0,
            fileName = "",
            fileSize = 0L,
            mimeType = "",
            thumbnailUrl = "",
            conversationSeq = 0L,
            isRead = false,
            createdAt = nowTime,
            location = com.example.data.websocket.LocationShareDto(lat, lng, address, name)
        )
        _messages.value = listOf(optimistic) + _messages.value
        registerPendingKey(tempId, conversationId)
        _conversations.value = _conversations.value.map { conv ->
            if (conv.id == conversationId) conv.copy(lastMessage = previewText, time = nowTime) else conv
        }
        viewModelScope.launch {
            val sentOk = shopRepository.sendLocationMessage(conversationId, lat, lng, address, name, idempotencyKeyFor(conversationId, tempId))
            if (!sentOk) {
                _messages.value = _messages.value.filterNot { it.id == tempId }
                _error.value = "تعذر إرسال الموقع حالياً"
                return@launch
            }
            try { shopRepository.syncMessagesFromServer(conversationId, 20) } catch (_: Exception) {}
        }
    }
    private val typingGate = java.util.concurrent.ConcurrentHashMap<String, Long>()
    fun sendTyping(conversationId: String, isTyping: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val last = typingGate[conversationId] ?: 0L
        if (isTyping) {
            if (now - last < 2000L) return
            typingGate[conversationId] = now
        } else {
            typingGate[conversationId] = 0L
        }
        wsClient.sendTyping(conversationId, isTyping)
    }
    fun markAsRead(conversationId: String) {
        wsClient.sendMarkRead(conversationId)
    }
    fun clearError() { _error.value = null }
    private var loadingOlder = false
    fun loadOlderMessages(conversationId: String) {
        if (loadingOlder) return
        if (_activeConversationId.value != conversationId) return
        loadingOlder = true
        viewModelScope.launch {
            try {
                val added = shopRepository.loadOlderMessages(conversationId, 100)
                if (added == 0) {
                    shopRepository.widenRecentWindow()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = "تعذر تحميل الرسائل الأقدم"
            } finally {
                loadingOlder = false
            }
        }
    }
    fun leaveConversation(conversationId: String) {
        if (_activeConversationId.value != conversationId) return
        messagesJob?.cancel()
        messagesJob = null
        wsClient.unsubscribeFromConversation(conversationId)
        _activeConversationId.value = null
        secureStorage.putString("active_conversation_id", "")
    }
    override fun onCleared() {
        super.onCleared()
        messagesJob?.cancel()
        typingClearJob?.cancel()
        reconnectedSubscribers.clear()
        // Never clobber a hook installed after this ViewModel owned it.
        if (wsClient.onReconnected === reconnectedDispatcher) wsClient.onReconnected = null
        _activeConversationId.value?.let { wsClient.unsubscribeFromConversation(it) }
        _activeConversationId.value = null
        secureStorage.putString("active_conversation_id", "")
    }
}
