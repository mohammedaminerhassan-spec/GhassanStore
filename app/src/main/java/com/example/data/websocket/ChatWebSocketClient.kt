package com.example.data.websocket

import android.util.Log
import com.example.core.security.SecureStorage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.*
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
    val product: ProductShareDto? = null
)

data class ProductShareDto(
    val id: String,
    val title: String,
    val price: Double,
    val currency: String,
    val image: String
)

@Singleton
class ChatWebSocketClient @Inject constructor(
    private val secureStorage: SecureStorage,
    @javax.inject.Named("ws_client") private val client: OkHttpClient,
    // P0 FIX: reconnect anchored to the app lifecycle. The old code stored the
    // CALLER's scope (viewModelScope) — when ChatViewModel died, reconnect died
    // for the whole app (call signaling included). connect(url) needs no scope.
    @com.example.core.common.ApplicationScope private val appScope: CoroutineScope
) {
    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var scope: CoroutineScope? = null
    private var targetUrl: String = ""
    private var reconnectAttempt = 0
    private val maxReconnectDelay = 30_000L
    // Thread-safe: touched from the OkHttp reader thread (onOpen resubscribe)
    // and the UI thread (subscribe/unsubscribe/disconnect).
    private val subscribedConversations: MutableSet<String> =
        java.util.Collections.synchronizedSet(java.util.LinkedHashSet())

    // replay=0: a replayed NewMessage would render as a duplicate message for
    // every new collector. State flows carry connection state instead.
    private val _events = MutableSharedFlow<ChatWsEvent>(replay = 0, extraBufferCapacity = 64)
    val events: SharedFlow<ChatWsEvent> = _events.asSharedFlow()

    private val _connectionState = MutableStateFlow(false)
    val connectionState: StateFlow<Boolean> = _connectionState.asStateFlow()

    // P0 FIX: app-lifecycle reconnect (see constructor). No caller scope needed.
    fun connect(url: String) {
        if (secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN).isNullOrBlank()) return
        targetUrl = url
        scope = appScope
        reconnectAttempt = 0
        doConnect()
    }

    private fun doConnect() {
        webSocket?.close(1000, "Reconnecting")
        webSocket = null
        _connectionState.value = false

        val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
        val request = Request.Builder()
            .url(targetUrl)
            .apply { if (token != null) addHeader("Authorization", "Bearer $token") }
            .build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                _connectionState.value = true
                _events.tryEmit(ChatWsEvent.Connected)
                reconnectAttempt = 0
                // Resubscribe to conversations (snapshot: the set is mutated from UI thread).
                val snapshot: List<String> = synchronized(subscribedConversations) {
                    subscribedConversations.toList()
                }
                snapshot.forEach { convId ->
                    sendJson(JSONObject().apply {
                        put("type", "subscribe")
                        put("conversationId", convId)
                    })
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
                            _events.tryEmit(ChatWsEvent.NewMessage(convId, msg))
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
                            _events.tryEmit(ChatWsEvent.Error(json.optString("error", "Unknown error")))
                        }
                        // Server acknowledgements for subscribe/unsubscribe/
                        // mark_read (see ChatWsController: "*_ack" with ok flag).
                        // Surface denials so the UI can explain them instead of
                        // hanging silently; successes need no action.
                        "subscribe_ack", "unsubscribe_ack", "mark_read_ack" -> {
                            if (!json.optBoolean("ok", true)) {
                                _events.tryEmit(ChatWsEvent.Error(json.optString("error", "forbidden")))
                            }
                        }
                        // "connected" frame duplicates onOpen (already emitted);
                        // "msg_ack" answers WS-sent messages (REST is the send
                        // path, so none are outstanding) — ignore both.
                    }
                } catch (e: Exception) {
                    Log.e("ChatWS", "Parse error: ${e.message}")
                }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                webSocket = null
                _connectionState.value = false
                if (response?.code == 401) {
                    _events.tryEmit(ChatWsEvent.AuthExpired)
                    return
                }
                _events.tryEmit(ChatWsEvent.Disconnected)
                scheduleReconnect()
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                webSocket = null
                _connectionState.value = false
                if (code == 4401) {
                    _events.tryEmit(ChatWsEvent.AuthExpired)
                    return
                }
                _events.tryEmit(ChatWsEvent.Disconnected)
                if (code != 1000) scheduleReconnect()
            }
        })
    }

    fun subscribeToConversation(conversationId: String) {
        // 50k fix: حد 500 محادثة لتجنب RAM bloat في subscribedConversations
        if (subscribedConversations.size > 500) {
            val oldest = subscribedConversations.firstOrNull()
            if (oldest != null) subscribedConversations.remove(oldest)
        }
        subscribedConversations.add(conversationId)
        sendJson(JSONObject().apply {
            put("type", "subscribe")
            put("conversationId", conversationId)
        })
    }

    fun unsubscribeFromConversation(conversationId: String) {
        subscribedConversations.remove(conversationId)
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

    fun sendSignal(
        targetUserId: String,
        signalType: String,
        payload: JSONObject,
        callType: String = "",
        roomName: String = "",
        callId: Long = 0L
    ): Boolean {
        // Root-cause fix: the backend drops any signal frame with callId <= 0,
        // so every signal MUST carry the REST-issued call id (BIGSERIAL).
        if (targetUserId.isBlank() || callId <= 0L) return false
        return sendJson(JSONObject().apply {
            put("type", "signal")
            put("targetUserId", targetUserId)
            put("signalType", signalType)
            put("callType", callType)
            put("roomName", roomName)
            put("callId", callId)
            put("payload", payload)
        })
    }

    fun sendPong() {
        sendJson(JSONObject().apply { put("type", "pong") })
    }

    private fun sendJson(json: JSONObject): Boolean {
        val ws = webSocket ?: return false
        return try { ws.send(json.toString()) } catch (_: Throwable) { false }
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        val delay = calculateBackoff()
        reconnectAttempt++
        reconnectJob = scope?.launch {
            kotlinx.coroutines.delay(delay)
            doConnect()
        }
    }

    private fun calculateBackoff(): Long {
        val base = 1_000L
        val exponential = base * (1L shl reconnectAttempt.coerceAtMost(5))
        return exponential.coerceAtMost(maxReconnectDelay)
    }

    fun disconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        try { webSocket?.close(1000, "User disconnected") } catch (_: Throwable) {}
        webSocket = null
        synchronized(subscribedConversations) { subscribedConversations.clear() }
        reconnectAttempt = 0
        _connectionState.value = false
    }

    companion object {
        private fun parseMessage(json: JSONObject): ChatMessageDto {
            val productJson = json.optJSONObject("product")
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
                product = if (productJson != null) ProductShareDto(
                    id = productJson.optString("id", ""),
                    title = productJson.optString("title", ""),
                    price = productJson.optDouble("price", 0.0),
                    currency = productJson.optString("currency", "MAD"),
                    image = productJson.optString("image", "")
                ) else null
            )
        }
    }
}