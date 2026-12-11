package com.example.data.websocket
import android.util.Log
import com.example.core.security.SecureStorage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
sealed class ChatWsEvent {
    data class NewMessage(val conversationId: String, val message: ChatMessageDto) : ChatWsEvent()
    data class Typing(val conversationId: String, val userId: String, val isTyping: Boolean) : ChatWsEvent()
    data class ReadReceipt(val conversationId: String, val userId: String) : ChatWsEvent()
    data class UserOnline(val userId: String) : ChatWsEvent()
    data class UserOffline(val userId: String) : ChatWsEvent()
    data class Signal(
        val fromUserId: String,
        val fromUserName: String,
        val signalType: String,
        val payload: JSONObject,
        val callType: String = "",
        val roomName: String = "",
        val callId: String = ""
    ) : ChatWsEvent()
    object Connected : ChatWsEvent()
    object Disconnected : ChatWsEvent()
    data class Error(val message: String) : ChatWsEvent()
    object AuthExpired : ChatWsEvent()
}
data class ChatMessageDto(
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
    val createdAt: String = "",
    val isMine: Boolean = false,
    val product: ProductShareDto? = null,
    val location: LocationShareDto? = null
)
data class LocationShareDto(
    val lat: Double,
    val lng: Double,
    val address: String,
    val name: String
)
data class ChatLiveEvent(
    val eventType: String,
    val productId: String,
    val count: Int
)
data class ProductShareDto(
    val id: String,
    val title: String,
    val price: Double,
    val currency: String,
    val image: String
)
@Singleton
// The WebSocketListener overrides name their first parameter `ws`, while the
// supertype calls it `webSocket`. Renaming it would shadow the `webSocket`
// field inside onFailure/onClosed, so the naming warning is suppressed.
@Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
class ChatWebSocketClient @Inject constructor(
    private val secureStorage: SecureStorage,
    @javax.inject.Named("ws_client") private val client: OkHttpClient,
    @com.example.core.common.ApplicationScope private val appScope: CoroutineScope
) {
    // Written from OkHttp callback threads and read from coroutines, so they
    // need volatile semantics (visibility), not just happens-to-work.
    @Volatile
    private var webSocket: WebSocket? = null
    @Volatile
    private var reconnectJob: Job? = null
    @Volatile
    private var scope: CoroutineScope? = null
    @Volatile
    private var targetUrl: String = ""
    @Volatile
    private var reconnectAttempt = 0
    @Volatile
    private var hadConnectedBefore = false
    private val maxReconnectDelay = 30_000L
    private val generation = java.util.concurrent.atomic.AtomicLong(0)
    private val subscribedConversations: MutableSet<String> =
        java.util.Collections.synchronizedSet(java.util.LinkedHashSet())
    private val _events = MutableSharedFlow<ChatWsEvent>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: SharedFlow<ChatWsEvent> = _events.asSharedFlow()
    // G-19: NewMessage gets its own deep-buffer flow — ephemeral typing /
    // presence floods on `events` can no longer evict undelivered messages.
    // NOTE for UI shard: ChatViewModel must collect `messageEvents` for
    // NewMessage and `events` for everything else.
    private val _messageEvents = MutableSharedFlow<ChatWsEvent.NewMessage>(
        replay = 0,
        extraBufferCapacity = 8192,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val messageEvents: SharedFlow<ChatWsEvent.NewMessage> = _messageEvents.asSharedFlow()
    private val connectLock = Any()
    private fun currentToken(): String? =
        com.example.core.security.TokenStore.getToken()
            ?: secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
    private val _connectionState = MutableStateFlow(false)
    val connectionState: StateFlow<Boolean> = _connectionState.asStateFlow()
    private val _liveEvents = MutableSharedFlow<ChatLiveEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val liveEvents: SharedFlow<ChatLiveEvent> = _liveEvents.asSharedFlow()
    @Volatile
    var onReconnected: (() -> Unit)? = null
    fun connect(url: String) {
        if (currentToken().isNullOrBlank()) return
        // A malformed BASE_URL used to throw from Request.Builder().url() on
        // every reconnect attempt. Fail once, quietly, instead.
        if (url.toHttpUrlOrNull() == null) {
            Log.w("ChatWS", "refusing to connect to an invalid WebSocket URL")
            return
        }
        if (targetUrl == url && webSocket != null && _connectionState.value) return
        targetUrl = url
        scope = appScope
        reconnectAttempt = 0
        doConnect()
    }
    // Process-lifetime entry point (MainActivity on login, ChatInboxPersister
    // after a silent refresh): call signaling must not depend on
    // ChatViewModel ever being created. Idempotent while already connected.
    fun connectDefault() {
        val base = com.example.BuildConfig.BASE_URL.trimEnd('/')
        val wsBase = when {
            base.startsWith("https://") -> base.replaceFirst("https://", "wss://")
            base.startsWith("http://") -> base.replaceFirst("http://", "ws://")
            else -> "wss://api.ghassanstore.ma"
        }
        connect("$wsBase/api/v1/ws/chat")
    }
    private fun doConnect() {
        // G-21: socket creation is serialized; generation bumps inside the
        // lock so concurrent connects cannot leak orphan sockets.
        synchronized(connectLock) { doConnectLocked() }
    }
    private fun doConnectLocked() {
        try {
        val gen = generation.incrementAndGet()
        webSocket?.close(1000, "Reconnecting")
        webSocket = null
        _connectionState.value = false
        val token = currentToken()
        val request = Request.Builder()
            .url(targetUrl)
            .apply { if (token != null) addHeader("Authorization", "Bearer $token") }
            .build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                if (gen != generation.get()) return
                _connectionState.value = true
                _events.tryEmit(ChatWsEvent.Connected)
                val wasReconnect = reconnectAttempt > 0 || hadConnectedBefore
                reconnectAttempt = 0
                hadConnectedBefore = true
                val snapshot: List<String> = synchronized(subscribedConversations) {
                    subscribedConversations.toList()
                }
                snapshot.forEach { convId ->
                    sendJson(JSONObject().apply {
                        put("type", "subscribe")
                        put("conversationId", convId)
                    })
                }
                if (wasReconnect) {
                    scope?.launch(Dispatchers.IO) {
                        runCatching { onReconnected?.invoke() }
                            .onFailure { Log.w("ChatWS", "reconnect hook failed: ${it.message}") }
                    }
                }
            }
            override fun onMessage(ws: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    val type = json.optString("type", "")
                    when (type) {
                        "new_message" -> {
                            val convId = json.optString("conversationId", "")
                            val msgJson = json.optJSONObject("message") ?: return
                            val msg = parseMessage(msgJson)
                            if (!_messageEvents.tryEmit(ChatWsEvent.NewMessage(convId, msg))) {
                                Log.w("ChatWS", "messageEvents buffer full — message conv=$convId may need REST resync")
                            }
                        }
                        "typing" -> {
                            val convId = json.optString("conversationId", "")
                            val userId = json.optString("userId", "")
                            val isTyping = json.optBoolean("isTyping", false)
                            _events.tryEmit(ChatWsEvent.Typing(convId, userId, isTyping))
                        }
                        "read_receipt" -> {
                            val convId = json.optString("conversationId", "")
                            val userId = json.optString("userId", "")
                            _events.tryEmit(ChatWsEvent.ReadReceipt(convId, userId))
                        }
                        "user_online" -> {
                            _events.tryEmit(ChatWsEvent.UserOnline(json.optString("userId", "")))
                        }
                        "user_offline" -> {
                            _events.tryEmit(ChatWsEvent.UserOffline(json.optString("userId", "")))
                        }
                        "signal" -> {
                            _events.tryEmit(ChatWsEvent.Signal(
                                fromUserId = json.optString("fromUserId", ""),
                                fromUserName = json.optString("fromUserName", ""),
                                signalType = json.optString("signalType", ""),
                                payload = json.optJSONObject("payload") ?: JSONObject(),
                                callType = json.optString("callType", ""),
                                roomName = json.optString("roomName", ""),
                                callId = json.optString("callId", "")
                            ))
                        }
                        "error" -> {
                            // Two backend shapes: {error:<code>} sync and
                            // {code:<CODE>,reason|message} async. Surface the
                            // machine code (callers distinguish moderation vs
                            // busy vs persist failures), and map the
                            // handshake-auth failure to AuthExpired so the
                            // persister refreshes the token and reconnects.
                            val errField = json.optString("error", "")
                            val codeField = json.optString("code", "")
                            if (errField == "unauthorized" || codeField == "unauthorized") {
                                _events.tryEmit(ChatWsEvent.AuthExpired)
                                scheduleReconnect()
                            } else if (codeField.isNotBlank()) {
                                val detail = json.optString("reason", "")
                                    .ifBlank { json.optString("message", "") }
                                _events.tryEmit(ChatWsEvent.Error(if (detail.isBlank()) codeField else "$codeField: $detail"))
                            } else {
                                _events.tryEmit(ChatWsEvent.Error(errField.ifBlank { "Unknown error" }))
                            }
                        }
                        "subscribe_ack", "unsubscribe_ack", "mark_read_ack" -> {
                            if (!json.optBoolean("ok", true)) {
                                _events.tryEmit(ChatWsEvent.Error(json.optString("error", "forbidden")))
                            }
                        }
                        "ping" -> {
                            ws.send("{\"type\":\"pong\"}")
                        }
                        "call_incoming", "call_accepted", "call_declined", "call_ended", "call_missed", "call_failed" -> {
                            com.example.data.calls.CallSignaling.handleJsonEvent(json)
                        }
                        "LIVE_EVENT" -> {
                            val eventType = json.optString("event", "")
                            val productId = json.optString("product_id", "")
                            val count = json.optInt("count_increment", 1).coerceAtLeast(1)
                            if (eventType.isNotBlank()) {
                                _liveEvents.tryEmit(ChatLiveEvent(eventType, productId, count))
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e("ChatWS", "Parse error: ${e.message}")
                }
            }
            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (gen != generation.get()) return
                webSocket = null
                _connectionState.value = false
                if (response?.code == 401) {
                    _events.tryEmit(ChatWsEvent.AuthExpired)
                    // Keep retrying with backoff: once any HTTP call refreshes
                    // the token, the next attempt connects again. Returning here
                    // left chat/calls dead until a chat screen was opened.
                    scheduleReconnect()
                    return
                }
                _events.tryEmit(ChatWsEvent.Disconnected)
                scheduleReconnect()
            }
            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (gen != generation.get()) return
                webSocket = null
                _connectionState.value = false
                if (code == 4401) {
                    _events.tryEmit(ChatWsEvent.AuthExpired)
                    scheduleReconnect()
                    return
                }
                _events.tryEmit(ChatWsEvent.Disconnected)
                if (code != 1000) scheduleReconnect()
            }
        })
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // OkHttp can throw synchronously for a bad URL or a broken DNS
            // lookup. On offline phones this repeated on every reconnect and
            // escaped into the application scope, killing the process.
            webSocket = null
            _connectionState.value = false
            Log.w("ChatWS", "connect failed: ${t.message}")
            _events.tryEmit(ChatWsEvent.Error("تعذر الاتصال بالمحادثة. تحقق من الاتصال."))
            scheduleReconnect()
        }
    }
    fun subscribeToConversation(conversationId: String) {
        synchronized(subscribedConversations) {
            if (subscribedConversations.size > 500) {
                val oldest = subscribedConversations.firstOrNull()
                if (oldest != null) subscribedConversations.remove(oldest)
            }
            subscribedConversations.add(conversationId)
        }
        sendJson(JSONObject().apply {
            put("type", "subscribe")
            put("conversationId", conversationId)
        })
    }
    fun unsubscribeFromConversation(conversationId: String) {
        synchronized(subscribedConversations) {
            subscribedConversations.remove(conversationId)
        }
        sendJson(JSONObject().apply {
            put("type", "unsubscribe")
            put("conversationId", conversationId)
        })
    }
    fun sendTyping(conversationId: String, isTyping: Boolean) {
        sendJson(JSONObject().apply {
            put("type", "typing")
            put("conversationId", conversationId)
            put("isTyping", isTyping)
        })
    }
    fun sendMarkRead(conversationId: String) {
        sendJson(JSONObject().apply {
            put("type", "mark_read")
            put("conversationId", conversationId)
        })
    }
    fun sendTextMessage(conversationId: String, text: String, idempotencyKey: String): Boolean {
        return sendJson(JSONObject().apply {
            put("type", "new_message")
            put("conversationId", conversationId)
            put("messageType", "text")
            put("text", text)
            put("idempotency_key", idempotencyKey)
        })
    }
    fun sendVoiceMessage(conversationId: String, mediaUrl: String, durationSeconds: Int, idempotencyKey: String): Boolean {
        return sendJson(JSONObject().apply {
            put("type", "new_message")
            put("conversationId", conversationId)
            put("messageType", "voice")
            put("text", "🎤 رسالة صوتية")
            put("mediaUrl", mediaUrl)
            put("durationSeconds", durationSeconds)
            put("idempotency_key", idempotencyKey)
        })
    }
    fun sendFileMessage(conversationId: String, mediaUrl: String, fileName: String, fileSize: Long, mimeType: String, idempotencyKey: String): Boolean {
        return sendJson(JSONObject().apply {
            put("type", "new_message")
            put("conversationId", conversationId)
            put("messageType", "file")
            put("text", "📎 $fileName")
            put("mediaUrl", mediaUrl)
            put("fileName", fileName)
            put("fileSize", fileSize)
            put("mimeType", mimeType)
            put("idempotency_key", idempotencyKey)
        })
    }
    fun sendProductMessage(conversationId: String, product: ProductShareDto, idempotencyKey: String): Boolean {
        return sendJson(JSONObject().apply {
            put("type", "new_message")
            put("conversationId", conversationId)
            put("messageType", "product")
            put("text", "📦 ${product.title}")
            put("product", JSONObject().apply {
                put("id", product.id)
                put("title", product.title)
                put("price", product.price)
                put("currency", product.currency)
                put("image", product.image)
            })
            put("idempotency_key", idempotencyKey)
        })
    }
    fun sendLocationMessage(conversationId: String, location: LocationShareDto, idempotencyKey: String): Boolean {
        val label = location.name.ifBlank { location.address }
        return sendJson(JSONObject().apply {
            put("type", "new_message")
            put("conversationId", conversationId)
            put("messageType", "location")
            put("text", label.ifBlank { "📍" })
            put("location", JSONObject().apply {
                put("lat", location.lat)
                put("lng", location.lng)
                put("address", location.address)
                put("name", location.name)
            })
            put("idempotency_key", idempotencyKey)
        })
    }
    private fun sendJson(json: JSONObject): Boolean {
        val ws = webSocket ?: return false
        return try { ws.send(json.toString()) } catch (_: Throwable) { false }
    }
    /** G-10: persister-side delayed reconnect (never a hard disconnect). */
    fun reconnectDelayed() {
        if (targetUrl.isBlank()) {
            connectDefault()
            return
        }
        scheduleReconnect()
    }
    private fun scheduleReconnect() {
        // No token (logged out) or no scope (not connected yet): nothing to retry.
        if (currentToken().isNullOrBlank()) return
        reconnectJob?.cancel()
        val delay = calculateBackoff()
        reconnectAttempt++
        val gen = generation.get()
        reconnectJob = scope?.launch {
            // G-20: background waits reschedule instead of dying silently —
            // the loop simply re-checks foreground after each backoff.
            while (true) {
                kotlinx.coroutines.delay(delay)
                if (gen != generation.get()) return@launch
                if (com.example.data.calls.AppForeground.isForeground) break
            }
            try {
                doConnect()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w("ChatWS", "reconnect failed: ${t.message}")
            }
        }
    }
    private fun calculateBackoff(): Long {
        val base = 1_000L
        val exponential = base * (1L shl reconnectAttempt.coerceAtMost(5))
        return (exponential.coerceAtMost(maxReconnectDelay)
            + kotlin.random.Random.nextLong(0L, 1_000L))
            .coerceAtMost(maxReconnectDelay + 1_000L)
    }
    fun disconnect() {
        generation.incrementAndGet()
        reconnectJob?.cancel()
        reconnectJob = null
        try { webSocket?.close(1000, "User disconnected") } catch (_: Throwable) {}
        webSocket = null
        // G-19/M-19: subscriptions survive a plain disconnect (reconnect
        // resubscribes them in onOpen); logout uses clearSubscriptions().
        reconnectAttempt = 0
        hadConnectedBefore = false
        _connectionState.value = false
    }
    fun clearSubscriptions() {
        synchronized(subscribedConversations) { subscribedConversations.clear() }
    }
    // G-20: in background FCM is the wakeup path — close the socket (its
    // 25s ping otherwise holds the radio forever) unless a call is live.
    // Messages persist server-side and re-sync on foreground reconnect.
    fun onAppBackground() {
        reconnectJob?.cancel()
        reconnectJob = null
        val callActive = try {
            com.example.data.calls.CallSessionManager.session.value != null
        } catch (_: Exception) { false }
        if (!callActive) {
            generation.incrementAndGet()
            try { webSocket?.close(1001, "Background") } catch (_: Throwable) {}
            webSocket = null
            _connectionState.value = false
        }
    }
    fun onAppForeground() {
        if (!targetUrl.isNullOrBlank() && webSocket == null &&
            !currentToken().isNullOrBlank()) {
            reconnectAttempt = 0
            doConnect()
        }
    }
    companion object {
        private fun parseMessage(json: JSONObject): ChatMessageDto {
            val productJson = json.optJSONObject("product")
            val locationJson = json.optJSONObject("location")
            val product = if (productJson != null) ProductShareDto(
                id = productJson.optString("id", ""),
                title = productJson.optString("title", ""),
                price = productJson.optDouble("price", 0.0),
                currency = productJson.optString("currency", "MAD"),
                image = productJson.optString("image", "")
            ) else null
            val location = if (locationJson != null) LocationShareDto(
                lat = locationJson.optDouble("lat", locationJson.optDouble("latitude", 0.0)),
                lng = locationJson.optDouble("lng", locationJson.optDouble("longitude", 0.0)),
                address = locationJson.optString("address", ""),
                name = locationJson.optString("name", "")
            ) else null
            return ChatMessageDto(
                id = json.optString("id", ""),
                senderId = json.optString("senderId", ""),
                senderName = json.optString("senderName", ""),
                senderAvatar = json.optString("senderAvatar", ""),
                text = json.optString("text", ""),
                messageType = json.optString("messageType", "text"),
                mediaUrl = json.optString("mediaUrl", ""),
                durationSeconds = json.optInt("durationSeconds", 0),
                fileName = json.optString("fileName", ""),
                fileSize = json.optLong("fileSize", 0),
                mimeType = json.optString("mimeType", ""),
                thumbnailUrl = json.optString("thumbnailUrl", ""),
                conversationSeq = json.optLong("conversation_seq", json.optLong("conversationSeq", 0L)),
                isRead = json.optBoolean("isRead", false),
                createdAt = json.optString("createdAt", ""),
                product = product,
                location = location
            )
        }
    }
}
