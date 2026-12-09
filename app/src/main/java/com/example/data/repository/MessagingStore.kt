package com.example.data.repository
import com.example.core.util.ServerTimestamp
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ShopDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
@OptIn(ExperimentalCoroutinesApi::class)
class MessagingStore(
    private val shopDao: ShopDao,
    private val aiApiService: AiApiService,
    private val session: SessionState,
    private val chatWsClient: com.example.data.websocket.ChatWebSocketClient?
) {
    fun getChatHistory(): Flow<List<com.example.data.database.ChatHistoryEntity>> = shopDao.getChatHistory()
    suspend fun sendChatMessage(sender: String, message: String) {
        shopDao.insertChatMessage(com.example.data.database.ChatHistoryEntity(sender = sender, message = message))
    }
    suspend fun clearChat() {
        shopDao.clearChatHistory()
    }
    suspend fun getConversations(): com.example.core.domain.Result<List<com.example.data.ai.dto.MessageConversationDto>> {
        val myId = session.currentUserValue()?.id ?: return com.example.core.domain.Result.Success(emptyList())
        try {
            val response = aiApiService.getConversations()
            if (response.isSuccessful) {
                val server = response.body().orEmpty()
                val mapped = mutableListOf<com.example.data.ai.dto.MessageConversationDto>()
                // The server's `time` is an epoch-ms string, but a cached or
                // legacy value can be a display string ("10:30"). Never let
                // that overwrite a good local timestamp with 0.
                val cachedById = shopDao.getConversations(myId).first().associateBy { it.id }
                for (c in server) {
                    shopDao.insertConversation(
                        com.example.data.database.ConversationEntity(
                            id = c.id,
                            user1Id = myId,
                            user2Id = c.otherUserId,
                            otherUserName = c.name.ifBlank { "محادثة" },
                            otherUserAvatar = c.otherUserAvatar,
                            lastMessage = c.lastMessage,
                            lastMessageAt = c.time.toLongOrNull()?.takeIf { it > 0L }
                                ?: cachedById[c.id]?.lastMessageAt
                                ?: 0L,
                            unreadCount = c.unreadCount,
                            isOnline = c.otherUserOnline
                        )
                    )
                    mapped.add(c.toMessageConversationDto())
                }
                if (server.isEmpty()) {
                    val cached = shopDao.getConversations(myId).first()
                    if (cached.isNotEmpty()) {
                        return com.example.core.domain.Result.Success(cached.map { c ->
                            com.example.data.ai.dto.MessageConversationDto(
                                id = c.id, name = c.otherUserName.ifBlank { "محادثة" }, avatarInitial = c.otherUserName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "؟",
                                avatarColor = "#7C3AED", lastMessage = c.lastMessage,
                                time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(c.lastMessageAt)),
                                unreadCount = c.unreadCount, isOnline = c.isOnline,
                                otherUserId = if (c.user1Id == myId) c.user2Id else c.user1Id, otherUserAvatar = c.otherUserAvatar
                            )
                        })
                    }
                }
                return com.example.core.domain.Result.Success(mapped)
            }
        } catch (_: Exception) {
        }
        val convs = shopDao.getConversations(myId).first()
        return com.example.core.domain.Result.Success(convs.map { c ->
            com.example.data.ai.dto.MessageConversationDto(
                id = c.id, name = c.otherUserName.ifBlank { "محادثة" }, avatarInitial = c.otherUserName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "؟",
                avatarColor = "#7C3AED", lastMessage = c.lastMessage,
                time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(c.lastMessageAt)),
                unreadCount = c.unreadCount, isOnline = c.isOnline,
                otherUserId = if (c.user1Id == myId) c.user2Id else c.user1Id, otherUserAvatar = c.otherUserAvatar
            )
        })
    }
    private fun com.example.data.ai.dto.ConversationResponseDto.toMessageConversationDto() =
        com.example.data.ai.dto.MessageConversationDto(
            id = id, name = name.ifBlank { "محادثة" },
            avatarInitial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "؟",
            avatarColor = "#7C3AED", lastMessage = lastMessage, time = time,
            unreadCount = unreadCount, isOnline = otherUserOnline, otherUserId = otherUserId,
            otherUserAvatar = otherUserAvatar
        )
    /**
     * The chat screen can hold an offline placeholder id ("local_..."):
     * sending to it always answered 404 and the message was lost.
     * Resolve it to the real server conversation first (creating it if the
     * connection is back), so the send actually reaches the server.
     */
    private suspend fun resolveSendableConversationId(conversationId: String): String? {
        if (!conversationId.startsWith("local_")) return conversationId
        val myId = session.currentUserValue()?.id ?: return null
        val conv = try {
            shopDao.getConversationById(conversationId).first()
        } catch (_: Exception) {
            null
        } ?: return null
        val peerId = if (conv.user1Id == myId) conv.user2Id else conv.user1Id
        if (peerId.isBlank()) return null
        val serverId = getOrCreateConversation(peerId, conv.otherUserName, conv.otherUserAvatar)
            ?: return null
        return serverId.takeIf { !it.startsWith("local_") }
    }
    suspend fun sendMessage(conversationId: String, message: String, idempotencyKey: String? = null): Boolean {
        if (session.currentUserValue()?.id.isNullOrBlank() || conversationId.isBlank() || message.isBlank()) return false
        val targetId = resolveSendableConversationId(conversationId) ?: return false
        val idem = if (!idempotencyKey.isNullOrBlank()) idempotencyKey else java.util.UUID.randomUUID().toString()
        return try {
            val response = aiApiService.sendConversationMessage(
                targetId,
                com.example.data.ai.dto.SendMessageRequestDto(
                    idempotencyKey = idem,
                    text = message.trim(),
                    messageType = "text"
                )
            )
            response.isSuccessful
        } catch (_: Exception) {
            false
        }
    }
    suspend fun sendProductMessage(conversationId: String, product: com.example.domain.repository.ProductShare, idempotencyKey: String? = null): Boolean {
        if (session.currentUserValue()?.id.isNullOrBlank() || conversationId.isBlank() || product.productId.isBlank()) return false
        val targetId = resolveSendableConversationId(conversationId) ?: return false
        val idem = if (!idempotencyKey.isNullOrBlank()) idempotencyKey else java.util.UUID.randomUUID().toString()
        return try {
            val response = aiApiService.sendConversationMessage(
                targetId,
                com.example.data.ai.dto.SendMessageRequestDto(
                    idempotencyKey = idem,
                    text = "📦 ${product.title}",
                    messageType = "product",
                    mediaUrl = product.imageUri,
                    product = com.example.data.ai.dto.ApiProductShareDto(
                        product.productId, product.title, product.price, product.currency, product.imageUri
                    )
                )
            )
            response.isSuccessful
        } catch (_: Exception) {
            false
        }
    }
    suspend fun sendLocationMessage(conversationId: String, lat: Double, lng: Double, address: String, name: String, idempotencyKey: String? = null): Boolean {
        if (session.currentUserValue()?.id.isNullOrBlank() || conversationId.isBlank()) return false
        if (lat < -90.0 || lat > 90.0 || lng < -180.0 || lng > 180.0) return false
        val targetId = resolveSendableConversationId(conversationId) ?: return false
        val idem = if (!idempotencyKey.isNullOrBlank()) idempotencyKey else java.util.UUID.randomUUID().toString()
        return try {
            val response = aiApiService.sendConversationMessage(
                targetId,
                com.example.data.ai.dto.SendMessageRequestDto(
                    idempotencyKey = idem,
                    text = name.ifBlank { address.ifBlank { "📍" } },
                    messageType = "location",
                    location = com.example.data.ai.dto.ApiLocationShareDto(
                        lat = lat,
                        lng = lng,
                        address = address,
                        name = name
                    )
                )
            )
            response.isSuccessful
        } catch (_: Exception) {
            false
        }
    }
    suspend fun sendVoiceMessage(conversationId: String, mediaUrl: String, durationSeconds: Int, idempotencyKey: String? = null): Boolean {
        if (session.currentUserValue()?.id.isNullOrBlank() || conversationId.isBlank() || mediaUrl.isBlank()) return false
        val targetId = resolveSendableConversationId(conversationId) ?: return false
        val idem = if (!idempotencyKey.isNullOrBlank()) idempotencyKey else java.util.UUID.randomUUID().toString()
        return try {
            val response = aiApiService.sendConversationMessage(
                targetId,
                com.example.data.ai.dto.SendMessageRequestDto(
                    idempotencyKey = idem,
                    text = "🎤 رسالة صوتية",
                    messageType = "voice",
                    mediaUrl = mediaUrl,
                    durationSeconds = durationSeconds.coerceIn(0, 86400),
                    mimeType = "audio/mp4"
                )
            )
            response.isSuccessful
        } catch (_: Exception) {
            false
        }
    }
    suspend fun sendFileMessage(
        conversationId: String,
        mediaUrl: String,
        fileName: String,
        fileSize: Long,
        mimeType: String,
        idempotencyKey: String? = null
    ): Boolean {
        if (session.currentUserValue()?.id.isNullOrBlank() || conversationId.isBlank() || mediaUrl.isBlank()) return false
        val isImage = mimeType.startsWith("image/")
        val targetId = resolveSendableConversationId(conversationId) ?: return false
        val idem = if (!idempotencyKey.isNullOrBlank()) idempotencyKey else java.util.UUID.randomUUID().toString()
        return try {
            val response = aiApiService.sendConversationMessage(
                targetId,
                com.example.data.ai.dto.SendMessageRequestDto(
                    idempotencyKey = idem,
                    text = if (isImage) "📷 صورة" else "📎 $fileName",
                    messageType = if (isImage) "image" else "file",
                    mediaUrl = mediaUrl,
                    fileName = fileName.take(255),
                    fileSize = fileSize.coerceIn(0L, 16L * 1024L * 1024L),
                    mimeType = mimeType.take(128),
                    thumbnailUrl = if (isImage) mediaUrl else ""
                )
            )
            response.isSuccessful
        } catch (_: Exception) {
            false
        }
    }
    suspend fun markConversationAsRead(conversationId: String) {
        val myId = session.currentUserValue()?.id ?: return
        shopDao.markMessagesAsRead(conversationId, myId)
        shopDao.resetConversationUnread(conversationId)
        try { aiApiService.markConversationRead(conversationId) } catch (_: Exception) {}
        try { chatWsClient?.sendMarkRead(conversationId) } catch (_: Throwable) {}
    }
    fun getConversation(conversationId: String): kotlinx.coroutines.flow.Flow<com.example.data.ai.dto.MessageConversationDto?> {
        return shopDao.getConversationById(conversationId).map { entity ->
            entity?.let {
                val otherId = if (it.user1Id == session.currentUserValue()?.id) it.user2Id else it.user1Id
                val initial = it.otherUserName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "؟"
                com.example.data.ai.dto.MessageConversationDto(
                    id = it.id,
                    name = it.otherUserName.ifBlank { "محادثة" },
                    avatarInitial = initial,
                    avatarColor = "#546E7A",
                    lastMessage = it.lastMessage,
                    time = it.lastMessageAt.toString(),
                    unreadCount = it.unreadCount,
                    isOnline = it.isOnline,
                    otherUserId = otherId,
                    otherUserAvatar = it.otherUserAvatar
                )
            }
        }
    }
    suspend fun getOrCreateConversation(
        userId: String,
        otherUserName: String = "",
        otherUserAvatar: String = ""
    ): String? = withContext(Dispatchers.IO) {
        val myId = session.currentUserValue()?.id ?: return@withContext null
        try {
            val response = aiApiService.getOrCreateConversation(userId)
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.conversationId.isNotEmpty()) {
                    val entity = com.example.data.database.ConversationEntity(
                        id = body.conversationId,
                        user1Id = myId,
                        user2Id = userId,
                        otherUserName = body.otherUserName.ifBlank { otherUserName.ifBlank { "محادثة" } },
                        otherUserAvatar = body.otherUserAvatar.ifBlank { otherUserAvatar },
                        isOnline = body.otherUserOnline,
                        lastMessageAt = System.currentTimeMillis()
                    )
                    shopDao.insertConversation(entity)
                    return@withContext body.conversationId
                }
            }
        } catch (_: Exception) {}
        val existing = shopDao.findConversationBetween(myId, userId)
        if (existing != null) return@withContext existing.id
        val localId = "local_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8)
        shopDao.insertConversation(
            com.example.data.database.ConversationEntity(
                id = localId,
                user1Id = myId,
                user2Id = userId,
                otherUserName = otherUserName.ifBlank { "محادثة" },
                otherUserAvatar = otherUserAvatar,
                lastMessageAt = System.currentTimeMillis()
            )
        )
        localId
    }
    /** Returns true when the message was newly inserted, false for a duplicate delivery. */
    suspend fun saveIncomingMessage(conversationId: String, message: com.example.data.websocket.ChatMessageDto): Boolean {
        val myId = session.currentUserValue()?.id
        val messageId = message.id.ifBlank { java.util.UUID.randomUUID().toString() }
        if (shopDao.findMessageById(messageId) != null) return false
        val serverTs = ServerTimestamp.parse(message.createdAt, System.currentTimeMillis())
        val msgEntity = com.example.data.database.MessageEntity(
            id = messageId,
            conversationId = conversationId,
            senderId = message.senderId,
            messageText = message.text,
            messageType = message.messageType,
            mediaUrl = message.mediaUrl,
            isRead = message.isRead || message.senderId == myId,
            timestamp = serverTs,
            durationSeconds = message.durationSeconds,
            fileName = message.fileName,
            fileSize = message.fileSize,
            mimeType = message.mimeType,
            thumbnailUrl = message.thumbnailUrl,
            conversationSeq = message.conversationSeq,
            productJson = if (message.location != null) {
                org.json.JSONObject().apply {
                    put("lat", message.location.lat)
                    put("lng", message.location.lng)
                    put("address", message.location.address)
                    put("name", message.location.name)
                }.toString()
            } else if (message.product != null) {
                org.json.JSONObject().apply {
                    put("id", message.product.id)
                    put("title", message.product.title)
                    put("price", message.product.price)
                    put("currency", message.product.currency)
                    put("image", message.product.image)
                }.toString()
            } else ""
        )
        return shopDao.insertIncomingMessageAtomic(
            entity = msgEntity,
            conversationId = conversationId,
            lastMessage = message.text.ifBlank { "📎 مرفق" },
            timestamp = msgEntity.timestamp,
            incrementUnread = message.senderId != myId
        )
    }
    suspend fun syncMessagesFromServer(conversationId: String, limit: Int = 100) = withContext(Dispatchers.IO) {
        try {
            val response = aiApiService.getConversationMessages(conversationId, limit = limit.coerceIn(1, 100), offset = 0)
            if (!response.isSuccessful) return@withContext false
            val myId = session.currentUserValue()?.id
            val remote = response.body()?.messages.orEmpty()
            if (remote.isEmpty()) return@withContext true
            val existingIds = shopDao.findExistingMessageIds(
                remote.map { it.id }.filter { it.isNotBlank() }).toHashSet()
            val entities = mutableListOf<com.example.data.database.MessageEntity>()
            for (message in remote) {
                if (message.id.isBlank()) continue
                if (message.id in existingIds) continue
                val product = message.product
                entities += com.example.data.database.MessageEntity(
                    id = message.id,
                    conversationId = conversationId,
                    senderId = message.senderId,
                    messageText = message.text,
                    messageType = message.messageType,
                    mediaUrl = message.mediaUrl,
                    isRead = message.isRead || message.senderId == myId,
                    timestamp = ServerTimestamp.parse(message.createdAt, System.currentTimeMillis()),
                    status = "SENT",
                    conversationSeq = message.conversationSeq,
                    durationSeconds = message.durationSeconds,
                    fileName = message.fileName,
                    fileSize = message.fileSize,
                    mimeType = message.mimeType,
                    thumbnailUrl = message.thumbnailUrl,
                    productJson = message.location?.let { l ->
                        org.json.JSONObject().apply {
                            put("lat", l.lat); put("lng", l.lng)
                            put("address", l.address); put("name", l.name)
                        }.toString()
                    } ?: product?.let { p ->
                        org.json.JSONObject().apply {
                            put("id", p.id); put("title", p.title); put("price", p.price)
                            put("currency", p.currency); put("image", p.image)
                        }.toString()
                    } ?: ""
                )
            }
            entities.sortBy { it.conversationSeq }
            if (entities.isNotEmpty()) {
                shopDao.insertMessages(entities)
                val newest = entities.maxBy { it.timestamp }
                shopDao.updateConversationLastMessageIfNewer(
                    conversationId,
                    newest.messageText.ifBlank { "📎 مرفق" },
                    newest.timestamp
                )
            }
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { false }
    }
    private val recentWindow = kotlinx.coroutines.flow.MutableStateFlow(60)
    fun getMessages(conversationId: String): Flow<List<com.example.data.database.MessageEntity>> =
        recentWindow.flatMapLatest { window ->
            shopDao.getRecentMessages(conversationId, window)
        }
    fun widenRecentWindow() {
        val next = (recentWindow.value + 100).coerceAtMost(500)
        if (next != recentWindow.value) recentWindow.value = next
    }
    // Backend cursor format (ConversationController): base64url("<seq>:<id>")
    // of the oldest message we already hold; the server returns the next
    // page strictly older than that anchor. (The previous offset math used
    // MAX(seq) as "oldest" with a constant offset, so page 2+ re-fetched the
    // same rows forever and history beyond the first window was unreachable.)
    private fun encodeOlderCursor(seq: Long, id: String): String =
        android.util.Base64.encodeToString(
            "$seq:$id".toByteArray(Charsets.UTF_8),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        )

    suspend fun loadOlderMessages(conversationId: String, limit: Int = 100): Int = withContext(Dispatchers.IO) {
        try {
            val page = limit.coerceIn(1, 100)
            val oldest = shopDao.oldestMessageRef(conversationId)
            val cursor = oldest?.takeIf { it.conversationSeq > 0L }?.let {
                encodeOlderCursor(it.conversationSeq, it.id)
            }
            val response = aiApiService.getConversationMessages(conversationId, limit = page, cursor = cursor)
            if (!response.isSuccessful) return@withContext 0
            val remote = response.body()?.messages.orEmpty()
            if (remote.isEmpty()) return@withContext 0
            val myId = session.currentUserValue()?.id
            val existingIds = shopDao.findExistingMessageIds(
                remote.map { it.id }.filter { it.isNotBlank() }).toHashSet()
            val entities = mutableListOf<com.example.data.database.MessageEntity>()
            for (message in remote) {
                if (message.id.isBlank()) continue
                if (message.id in existingIds) continue
                val product = message.product
                entities += com.example.data.database.MessageEntity(
                    id = message.id,
                    conversationId = conversationId,
                    senderId = message.senderId,
                    messageText = message.text,
                    messageType = message.messageType,
                    mediaUrl = message.mediaUrl,
                    isRead = message.isRead || message.senderId == myId,
                    timestamp = ServerTimestamp.parse(message.createdAt, System.currentTimeMillis()),
                    status = "SENT",
                    conversationSeq = message.conversationSeq,
                    durationSeconds = message.durationSeconds,
                    fileName = message.fileName,
                    fileSize = message.fileSize,
                    mimeType = message.mimeType,
                    thumbnailUrl = message.thumbnailUrl,
                    productJson = message.location?.let { l ->
                        org.json.JSONObject().apply {
                            put("lat", l.lat); put("lng", l.lng)
                            put("address", l.address); put("name", l.name)
                        }.toString()
                    } ?: product?.let { p ->
                        org.json.JSONObject().apply {
                            put("id", p.id); put("title", p.title); put("price", p.price)
                            put("currency", p.currency); put("image", p.image)
                        }.toString()
                    } ?: ""
                )
            }
            entities.sortBy { it.conversationSeq }
            if (entities.isEmpty()) return@withContext 0
            shopDao.insertMessages(entities)
            widenRecentWindow()
            entities.size
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { 0 }
    }
}
