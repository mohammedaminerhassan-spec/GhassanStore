package com.ghassanstore.app.data.repository
import com.ghassanstore.app.core.util.ServerTimestamp
import com.ghassanstore.app.data.ai.remote.AiApiService
import com.ghassanstore.app.data.database.ShopDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
@OptIn(ExperimentalCoroutinesApi::class)
class MessagingStore(
    private val shopDao: ShopDao,
    private val aiApiService: AiApiService,
    private val session: SessionState,
    private val chatWsClient: com.ghassanstore.app.data.websocket.ChatWebSocketClient?
) {
    private val flushMutex = Mutex()
    private companion object { const val MAX_MESSAGE_ATTEMPTS = 5 }
    fun getChatHistory(): Flow<List<com.ghassanstore.app.data.database.ChatHistoryEntity>> = shopDao.getChatHistory()
    suspend fun sendChatMessage(sender: String, message: String) {
        shopDao.insertChatMessage(com.ghassanstore.app.data.database.ChatHistoryEntity(sender = sender, message = message))
    }
    suspend fun clearChat() {
        shopDao.clearChatHistory()
    }
    suspend fun getConversations(): com.ghassanstore.app.core.domain.Result<List<com.ghassanstore.app.data.ai.dto.MessageConversationDto>> {
        val myId = session.currentUserValue()?.id ?: return com.ghassanstore.app.core.domain.Result.Success(emptyList())
        try {
            val response = aiApiService.getConversations()
            if (response.isSuccessful) {
                val server = response.body().orEmpty()
                val mapped = mutableListOf<com.ghassanstore.app.data.ai.dto.MessageConversationDto>()
                val cachedById = shopDao.getConversations(myId).first().associateBy { it.id }
                for (c in server) {
                    val cached = cachedById[c.id]
                    val serverTime = c.time.toLongOrNull()?.takeIf { it > 0L } ?: 0L
                    val mergedTime = if (serverTime > 0L) serverTime else (cached?.lastMessageAt ?: 0L)
                    shopDao.insertConversation(
                        com.ghassanstore.app.data.database.ConversationEntity(
                            id = c.id,
                            user1Id = myId,
                            user2Id = c.otherUserId,
                            otherUserName = c.name.ifBlank { "محادثة" },
                            otherUserAvatar = c.otherUserAvatar,
                            lastMessage = if (cached != null && cached.lastMessageAt > mergedTime) cached.lastMessage else c.lastMessage,
                            lastMessageAt = maxOf(mergedTime, cached?.lastMessageAt ?: 0L),
                            unreadCount = if (cached != null && cached.lastMessageAt > mergedTime) cached.unreadCount else c.unreadCount,
                            isOnline = c.otherUserOnline,
                            lastSeq = cached?.lastSeq ?: 0L,
                            historyExhausted = cached?.historyExhausted ?: false
                        )
                    )
                    mapped.add(c.toMessageConversationDto())
                }
                try {
                    if (server.isEmpty()) {
                        shopDao.deleteAllServerConversationsForOwner(myId)
                    } else {
                        shopDao.deleteConversationsForOwnerNotIn(myId, server.map { it.id })
                    }
                    for (emptyLocalId in shopDao.getEmptyLocalConversationIds()) {
                        shopDao.deleteConversationRow(emptyLocalId)
                    }
                } catch (_: Exception) {}
                if (server.isEmpty()) {
                    val cached = shopDao.getConversations(myId).first()
                    if (cached.isNotEmpty()) {
                        return com.ghassanstore.app.core.domain.Result.Success(cached.map { c ->
                            com.ghassanstore.app.data.ai.dto.MessageConversationDto(
                                id = c.id, name = c.otherUserName.ifBlank { "محادثة" }, avatarInitial = c.otherUserName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "؟",
                                avatarColor = "#7C3AED", lastMessage = c.lastMessage,
                                time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(c.lastMessageAt)),
                                unreadCount = c.unreadCount, isOnline = c.isOnline,
                                otherUserId = if (c.user1Id == myId) c.user2Id else c.user1Id, otherUserAvatar = c.otherUserAvatar
                            )
                        })
                    }
                }
                return com.ghassanstore.app.core.domain.Result.Success(mapped)
            }
            if (response.code() == 401) {
                return com.ghassanstore.app.core.domain.Result.Error(com.ghassanstore.app.core.domain.AppError.Auth.Unauthorized)
            }
            return com.ghassanstore.app.core.domain.Result.Error(
                com.ghassanstore.app.core.domain.AppError.Network.ServerError(response.code(), null)
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        val convs = shopDao.getConversations(myId).first()
        return com.ghassanstore.app.core.domain.Result.Success(convs.map { c ->
            com.ghassanstore.app.data.ai.dto.MessageConversationDto(
                id = c.id, name = c.otherUserName.ifBlank { "محادثة" }, avatarInitial = c.otherUserName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "؟",
                avatarColor = "#7C3AED", lastMessage = c.lastMessage,
                time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(c.lastMessageAt)),
                unreadCount = c.unreadCount, isOnline = c.isOnline,
                otherUserId = if (c.user1Id == myId) c.user2Id else c.user1Id, otherUserAvatar = c.otherUserAvatar
            )
        })
    }
    private fun com.ghassanstore.app.data.ai.dto.ConversationResponseDto.toMessageConversationDto() =
        com.ghassanstore.app.data.ai.dto.MessageConversationDto(
            id = id, name = name.ifBlank { "محادثة" },
            avatarInitial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "؟",
            avatarColor = "#7C3AED", lastMessage = lastMessage, time = time,
            unreadCount = unreadCount, isOnline = otherUserOnline, otherUserId = otherUserId,
            otherUserAvatar = otherUserAvatar
        )
    private suspend fun resolveSendableConversationId(conversationId: String): String? {
        if (!conversationId.startsWith("local_")) return conversationId
        val myId = session.currentUserValue()?.id ?: return null
        val conv = try {
            shopDao.getConversationById(conversationId).first()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return null
        val peerId = if (conv.user1Id == myId) conv.user2Id else conv.user1Id
        if (peerId.isBlank()) return null
        val serverId = getOrCreateConversation(peerId, conv.otherUserName, conv.otherUserAvatar)
            ?: return null
        return serverId.takeIf { !it.startsWith("local_") }
    }
    private suspend fun deliverPending(
        targetId: String,
        request: com.ghassanstore.app.data.ai.dto.SendMessageRequestDto,
        pending: com.ghassanstore.app.data.database.MessageEntity
    ): Boolean {
        try {
            shopDao.insertMessage(pending)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        return try {
            val response = aiApiService.sendConversationMessage(targetId, request)
            if (!response.isSuccessful) return false
            val body = response.body()
            val serverId = body?.id?.takeIf { it.isNotBlank() }
            val sentTs = body?.createdAt?.let { ServerTimestamp.parse(it, pending.timestamp) } ?: pending.timestamp
            if (serverId != null && serverId != pending.id) {
                shopDao.replaceMessageId(pending.id, pending.copy(id = serverId, conversationId = targetId, status = "SENT", timestamp = sentTs, attemptCount = 0, nextRetryAt = 0L))
            } else {
                shopDao.insertMessage(pending.copy(conversationId = targetId, status = "SENT", timestamp = sentTs, attemptCount = 0, nextRetryAt = 0L))
            }
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
    private fun pendingEntity(
        conversationId: String, idem: String, messageType: String, text: String,
        mediaUrl: String = "", durationSeconds: Int = 0, fileName: String = "",
        fileSize: Long = 0L, mimeType: String = "", thumbnailUrl: String = "", productJson: String = ""
    ) = com.ghassanstore.app.data.database.MessageEntity(
        id = idem,
        conversationId = conversationId,
        senderId = session.currentUserValue()?.id.orEmpty(),
        messageText = text,
        messageType = messageType,
        mediaUrl = mediaUrl,
        isRead = true,
        timestamp = System.currentTimeMillis(),
        idempotencyKey = idem,
        status = "PENDING",
        durationSeconds = durationSeconds,
        fileName = fileName,
        fileSize = fileSize,
        mimeType = mimeType,
        thumbnailUrl = thumbnailUrl,
        productJson = productJson
    )
    suspend fun flushPendingMessages(conversationId: String): Int {
        if (!flushMutex.tryLock()) return 0
        try {
            return flushPendingMessagesLocked(conversationId)
        } finally {
            flushMutex.unlock()
        }
    }
    suspend fun flushAllPendingMessages(): Int {
        val convIds = try { shopDao.getConversationsWithPendingMessages() }
            catch (_: Exception) { emptyList() }
        var total = 0
        for (id in convIds) total += flushPendingMessages(id)
        return total
    }

    private suspend fun flushPendingMessagesLocked(conversationId: String): Int {
        val pending = try {
            shopDao.getPendingMessages(conversationId)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { return 0 }
        if (pending.isEmpty()) return 0
        val targetId = resolveSendableConversationId(conversationId) ?: return 0
        var flushed = 0
        for (row in pending) {
            val request = com.ghassanstore.app.data.ai.dto.SendMessageRequestDto(
                idempotencyKey = row.idempotencyKey.ifBlank { row.id },
                text = row.messageText,
                messageType = row.messageType,
                mediaUrl = row.mediaUrl,
                durationSeconds = row.durationSeconds,
                fileName = row.fileName,
                fileSize = row.fileSize,
                mimeType = row.mimeType,
                thumbnailUrl = row.thumbnailUrl,
                product = if (row.messageType == "product" && row.productJson.isNotBlank()) {
                    try {
                        val p = org.json.JSONObject(row.productJson)
                        com.ghassanstore.app.data.ai.dto.ApiProductShareDto(
                            id = p.optString("id", ""), title = p.optString("title", ""),
                            price = p.optDouble("price", 0.0), currency = p.optString("currency", "MAD"),
                            image = p.optString("image", "")
                        )
                    } catch (_: Exception) { null }
                } else null,
                location = if (row.messageType == "location" && row.productJson.isNotBlank()) {
                    try {
                        val l = org.json.JSONObject(row.productJson)
                        com.ghassanstore.app.data.ai.dto.ApiLocationShareDto(
                            lat = l.optDouble("lat", 0.0), lng = l.optDouble("lng", 0.0),
                            address = l.optString("address", ""), name = l.optString("name", "")
                        )
                    } catch (_: Exception) { null }
                } else null
            )
            if (deliverPending(targetId, request, row)) {
                flushed++
            } else {
                val attempts = row.attemptCount + 1
                val terminal = attempts >= MAX_MESSAGE_ATTEMPTS
                val backoffMs = (30_000L * (1L shl attempts.coerceIn(0, 5))).coerceAtMost(30L * 60L * 1000L)
                try {
                    shopDao.updateMessageRetryState(
                        row.id, attempts,
                        if (terminal) 0L else System.currentTimeMillis() + backoffMs,
                        if (terminal) "FAILED" else "PENDING"
                    )
                } catch (_: Exception) {}
                break
            }
        }
        return flushed
    }
    private fun isServerMediaUrl(u: String): Boolean =
        u.startsWith("https://") ||
            (com.ghassanstore.app.BuildConfig.DEBUG && u.startsWith("http://")) ||
            u.startsWith("/uploads/") || u.startsWith("/api/v1/media/")
    suspend fun sendMessage(conversationId: String, message: String, idempotencyKey: String? = null): Boolean {
        if (session.currentUserValue()?.id.isNullOrBlank() || conversationId.isBlank() || message.isBlank()) return false
        if (message.trim().length > 2000) return false
        val targetId = resolveSendableConversationId(conversationId) ?: return false
        val idem = if (!idempotencyKey.isNullOrBlank()) idempotencyKey else java.util.UUID.randomUUID().toString()
        val text = message.trim()
        return deliverPending(
            targetId,
            com.ghassanstore.app.data.ai.dto.SendMessageRequestDto(idempotencyKey = idem, text = text, messageType = "text"),
            pendingEntity(conversationId, idem, "text", text)
        )
    }
    suspend fun sendProductMessage(conversationId: String, product: com.ghassanstore.app.domain.repository.ProductShare, idempotencyKey: String? = null): Boolean {
        if (session.currentUserValue()?.id.isNullOrBlank() || conversationId.isBlank() || product.productId.isBlank()) return false
        if (product.imageUri.isNotBlank() && !isServerMediaUrl(product.imageUri)) return false
        val targetId = resolveSendableConversationId(conversationId) ?: return false
        val idem = if (!idempotencyKey.isNullOrBlank()) idempotencyKey else java.util.UUID.randomUUID().toString()
        val productJson = org.json.JSONObject().apply {
            put("id", product.productId); put("title", product.title)
            put("price", product.price); put("currency", product.currency); put("image", product.imageUri)
        }.toString()
        return deliverPending(
            targetId,
            com.ghassanstore.app.data.ai.dto.SendMessageRequestDto(
                idempotencyKey = idem,
                text = "📦 ${product.title}",
                messageType = "product",
                mediaUrl = product.imageUri,
                product = com.ghassanstore.app.data.ai.dto.ApiProductShareDto(
                    product.productId, product.title, product.price, product.currency, product.imageUri
                )
            ),
            pendingEntity(conversationId, idem, "product", "📦 ${product.title}", mediaUrl = product.imageUri, productJson = productJson)
        )
    }
    suspend fun sendLocationMessage(conversationId: String, lat: Double, lng: Double, address: String, name: String, idempotencyKey: String? = null): Boolean {
        if (session.currentUserValue()?.id.isNullOrBlank() || conversationId.isBlank()) return false
        if (lat < -90.0 || lat > 90.0 || lng < -180.0 || lng > 180.0) return false
        val targetId = resolveSendableConversationId(conversationId) ?: return false
        val idem = if (!idempotencyKey.isNullOrBlank()) idempotencyKey else java.util.UUID.randomUUID().toString()
        val label = name.ifBlank { address.ifBlank { "📍" } }
        val locationJson = org.json.JSONObject().apply {
            put("lat", lat); put("lng", lng); put("address", address); put("name", name)
        }.toString()
        return deliverPending(
            targetId,
            com.ghassanstore.app.data.ai.dto.SendMessageRequestDto(
                idempotencyKey = idem,
                text = label,
                messageType = "location",
                location = com.ghassanstore.app.data.ai.dto.ApiLocationShareDto(lat = lat, lng = lng, address = address, name = name)
            ),
            pendingEntity(conversationId, idem, "location", label, productJson = locationJson)
        )
    }
    suspend fun sendVoiceMessage(conversationId: String, mediaUrl: String, durationSeconds: Int, idempotencyKey: String? = null): Boolean {
        if (session.currentUserValue()?.id.isNullOrBlank() || conversationId.isBlank() || mediaUrl.isBlank()) return false
        if (!isServerMediaUrl(mediaUrl)) return false
        val targetId = resolveSendableConversationId(conversationId) ?: return false
        val idem = if (!idempotencyKey.isNullOrBlank()) idempotencyKey else java.util.UUID.randomUUID().toString()
        val dur = durationSeconds.coerceIn(0, 86400)
        return deliverPending(
            targetId,
            com.ghassanstore.app.data.ai.dto.SendMessageRequestDto(
                idempotencyKey = idem,
                text = "🎤 رسالة صوتية",
                messageType = "voice",
                mediaUrl = mediaUrl,
                durationSeconds = dur,
                mimeType = "audio/mp4"
            ),
            pendingEntity(conversationId, idem, "voice", "🎤 رسالة صوتية", mediaUrl = mediaUrl, durationSeconds = dur, mimeType = "audio/mp4")
        )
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
        if (!isServerMediaUrl(mediaUrl)) return false
        val isImage = mimeType.startsWith("image/")
        val targetId = resolveSendableConversationId(conversationId) ?: return false
        val idem = if (!idempotencyKey.isNullOrBlank()) idempotencyKey else java.util.UUID.randomUUID().toString()
        val cleanName = fileName.take(255)
        val cleanSize = fileSize.coerceIn(0L, 16L * 1024L * 1024L)
        val cleanMime = mimeType.take(128)
        val msgType = if (isImage) "image" else "file"
        val msgText = if (isImage) "📷 صورة" else "📎 $fileName"
        return deliverPending(
            targetId,
            com.ghassanstore.app.data.ai.dto.SendMessageRequestDto(
                idempotencyKey = idem,
                text = msgText,
                messageType = msgType,
                mediaUrl = mediaUrl,
                fileName = cleanName,
                fileSize = cleanSize,
                mimeType = cleanMime,
                thumbnailUrl = if (isImage) mediaUrl else ""
            ),
            pendingEntity(
                conversationId, idem, msgType, msgText, mediaUrl = mediaUrl,
                fileName = cleanName, fileSize = cleanSize, mimeType = cleanMime,
                thumbnailUrl = if (isImage) mediaUrl else ""
            )
        )
    }
    suspend fun markConversationAsRead(conversationId: String) {
        val myId = session.currentUserValue()?.id ?: return
        shopDao.markMessagesAsRead(conversationId, myId)
        shopDao.resetConversationUnread(conversationId)
        val restOk = try {
            aiApiService.markConversationRead(conversationId).isSuccessful
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { false }
        if (!restOk) {
            android.util.Log.w("MessagingStore", "markConversationRead REST failed conv=$conversationId (will re-sync)")
        }
        try { chatWsClient?.sendMarkRead(conversationId) } catch (_: Throwable) {}
    }
    fun getConversation(conversationId: String): kotlinx.coroutines.flow.Flow<com.ghassanstore.app.data.ai.dto.MessageConversationDto?> {
        return shopDao.getConversationById(conversationId).map { entity ->
            entity?.let {
                val otherId = if (it.user1Id == session.currentUserValue()?.id) it.user2Id else it.user1Id
                val initial = it.otherUserName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "؟"
                com.ghassanstore.app.data.ai.dto.MessageConversationDto(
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
                    val preExisting = try { shopDao.findConversationBetween(myId, userId) } catch (_: Exception) { null }
                    val entity = com.ghassanstore.app.data.database.ConversationEntity(
                        id = body.conversationId,
                        user1Id = myId,
                        user2Id = userId,
                        otherUserName = body.otherUserName.ifBlank { otherUserName.ifBlank { "محادثة" } },
                        otherUserAvatar = body.otherUserAvatar.ifBlank { otherUserAvatar },
                        isOnline = body.otherUserOnline,
                        lastMessageAt = System.currentTimeMillis()
                    )
                    shopDao.insertConversation(entity)
                    try {
                        if (preExisting != null && preExisting.id.startsWith("local_") && preExisting.id != body.conversationId) {
                            shopDao.remapLocalConversation(preExisting.id, body.conversationId)
                        }
                    } catch (_: Exception) {}
                    return@withContext body.conversationId
                }
            }
        } catch (_: Exception) {}
        val existing = shopDao.findConversationBetween(myId, userId)
        if (existing != null) return@withContext existing.id
        val localId = "local_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8)
        shopDao.insertConversation(
            com.ghassanstore.app.data.database.ConversationEntity(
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
    suspend fun saveIncomingMessage(conversationId: String, message: com.ghassanstore.app.data.websocket.ChatMessageDto): Boolean {
        val myId = session.currentUserValue()?.id
        val messageId = message.id.takeIf { it.isNotBlank() } ?: run {
            android.util.Log.w("MessagingStore", "dropped WS message without id conv=$conversationId seq=${message.conversationSeq}")
            return false
        }
        if (shopDao.findMessageById(messageId) != null) return false
        val serverTs = ServerTimestamp.parse(message.createdAt, System.currentTimeMillis())
        val msgEntity = com.ghassanstore.app.data.database.MessageEntity(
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
            idempotencyKey = messageId,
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
        val inserted = shopDao.insertIncomingMessageAtomic(
            entity = msgEntity,
            conversationId = conversationId,
            lastMessage = message.text.ifBlank { "📎 مرفق" },
            timestamp = msgEntity.timestamp,
            incrementUnread = message.senderId != myId
        )
        if (inserted && message.conversationSeq > 0L) {
            try { shopDao.updateConversationLastSeq(conversationId, message.conversationSeq) } catch (_: Exception) {}
        }
        return inserted
    }
    private fun remoteToEntity(
        message: com.ghassanstore.app.data.ai.dto.ApiMessageDto,
        conversationId: String,
        myId: String?
    ): com.ghassanstore.app.data.database.MessageEntity {
        val product = message.product
        return com.ghassanstore.app.data.database.MessageEntity(
            id = message.id,
            conversationId = conversationId,
            senderId = message.senderId,
            messageText = message.text,
            messageType = message.messageType,
            mediaUrl = message.mediaUrl,
            isRead = message.isRead || message.senderId == myId,
            timestamp = ServerTimestamp.parse(message.createdAt, System.currentTimeMillis()),
            idempotencyKey = message.id,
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

    suspend fun syncMessagesFromServer(conversationId: String, limit: Int = 100) = withContext(Dispatchers.IO) {
        try { flushPendingMessages(conversationId) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
        try {
            val pageSize = limit.coerceIn(1, 100)
            val myId = session.currentUserValue()?.id
            val preMaxSeq = try { shopDao.maxConversationSeq(conversationId) ?: 0L } catch (_: Exception) { 0L }
            val windowIds = mutableListOf<String>()
            var windowMinSeq = Long.MAX_VALUE
            var windowMaxSeq = 0L
            var offset = 0
            var fetchedAny = false
            var pages = 0
            while (pages++ < 10) {
                val response = aiApiService.getConversationMessages(conversationId, limit = pageSize, offset = offset)
                if (!response.isSuccessful) return@withContext false
                val remote = response.body()?.messages.orEmpty()
                if (remote.isEmpty()) break
                fetchedAny = true
                val entities = remote.filter { it.id.isNotBlank() }
                    .map { remoteToEntity(it, conversationId, myId) }
                    .sortedBy { it.conversationSeq }
                if (entities.isNotEmpty()) {
                    shopDao.insertMessages(entities)
                    val newest = entities.maxByOrNull { it.timestamp }
                    if (newest != null) {
                        shopDao.updateConversationLastMessageIfNewer(
                            conversationId,
                            newest.messageText.ifBlank { "📎 مرفق" },
                            newest.timestamp
                        )
                    }
                    val pageMinSeq = entities.minOf { it.conversationSeq }
                    val pageMaxSeq = entities.maxOf { it.conversationSeq }
                    if (pageMinSeq in 1 until windowMinSeq) windowMinSeq = pageMinSeq
                    if (pageMaxSeq > windowMaxSeq) windowMaxSeq = pageMaxSeq
                    windowIds.addAll(entities.map { it.id })
                    if (pageMaxSeq > 0L) {
                        try { shopDao.updateConversationLastSeq(conversationId, pageMaxSeq) } catch (_: Exception) {}
                    }
                    if (preMaxSeq <= 0L || pageMinSeq <= preMaxSeq + 1L || pageMinSeq <= 0L) break
                }
                if (remote.size < pageSize) break
                offset += pageSize
            }
            if (!fetchedAny) return@withContext true
            if (windowIds.isNotEmpty() && windowMinSeq != Long.MAX_VALUE && windowMaxSeq >= windowMinSeq) {
                try { shopDao.deleteMessagesInSeqWindow(conversationId, windowMinSeq, windowMaxSeq, windowIds.distinct()) } catch (_: Exception) {}
            }
            if (myId != null) {
                try { shopDao.recomputeConversationUnread(conversationId, myId) } catch (_: Exception) {}
            }
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { false }
    }
    private val recentWindow = kotlinx.coroutines.flow.MutableStateFlow(60)
    fun getMessages(conversationId: String): Flow<List<com.ghassanstore.app.data.database.MessageEntity>> =
        recentWindow.flatMapLatest { window ->
            shopDao.getRecentMessages(conversationId, window)
        }
    fun widenRecentWindow() {
        val next = (recentWindow.value + 100).coerceAtMost(500)
        if (next != recentWindow.value) recentWindow.value = next
    }
    private fun encodeOlderCursor(seq: Long, id: String): String =
        android.util.Base64.encodeToString(
            "$seq:$id".toByteArray(Charsets.UTF_8),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        )

    suspend fun loadOlderMessages(conversationId: String, limit: Int = 100): Int = withContext(Dispatchers.IO) {
        try { flushPendingMessages(conversationId) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
        try {
            val exhausted = try { shopDao.isHistoryExhausted(conversationId) } catch (_: Exception) { null }
            if (exhausted == true) return@withContext 0
            val page = limit.coerceIn(1, 100)
            val oldest = shopDao.oldestMessageRef(conversationId)
            val cursor = oldest?.takeIf { it.conversationSeq > 0L }?.let {
                encodeOlderCursor(it.conversationSeq, it.id)
            }
            val response = aiApiService.getConversationMessages(conversationId, limit = page, cursor = cursor)
            if (!response.isSuccessful) return@withContext 0
            val body = response.body() ?: return@withContext 0
            val remote = body.messages.orEmpty()
            val hasMoreServerHistory = body.hasMore && !body.nextCursor.isNullOrBlank()
            if (remote.isEmpty()) {
                try { shopDao.markConversationHistoryExhausted(conversationId) } catch (_: Exception) {}
                return@withContext 0
            }
            val myId = session.currentUserValue()?.id
            val existingIds = shopDao.findExistingMessageIds(
                remote.map { it.id }.filter { it.isNotBlank() }).toHashSet()
            val entities = remote.filter { it.id.isNotBlank() }
                .map { remoteToEntity(it, conversationId, myId) }
                .sortedBy { it.conversationSeq }
            val insertedCount = entities.count { it.id !in existingIds }
            if (entities.isNotEmpty()) {
                shopDao.insertMessages(entities)
            }
            // Last page (hasMore == false) still contains valid older messages:
            // insert them first, then mark history exhausted.
            if (!hasMoreServerHistory) {
                try { shopDao.markConversationHistoryExhausted(conversationId) } catch (_: Exception) {}
            }
            widenRecentWindow()
            insertedCount
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { 0 }
    }
}
