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
import javax.inject.Inject
import javax.inject.Singleton

sealed class AnalyticsWsEvent {
    object Connecting : AnalyticsWsEvent()
    object Connected : AnalyticsWsEvent()
    data class LiveEvent(val eventType: String, val productId: String, val count: Int) : AnalyticsWsEvent()
    data class Error(val message: String) : AnalyticsWsEvent()
    object AuthExpired : AnalyticsWsEvent()
    object Disconnected : AnalyticsWsEvent()
}

@Singleton
class AnalyticsWebSocketClient @Inject constructor(
    private val secureStorage: SecureStorage,

    @javax.inject.Named("ws_client") private val client: OkHttpClient,

    @com.example.core.common.ApplicationScope private val appScope: CoroutineScope
) {
    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var scope: CoroutineScope? = null
    private var targetUrl: String = ""
    private var reconnectAttempt = 0
    private val maxReconnectDelay = 30_000L

    private val _liveEvents = MutableSharedFlow<AnalyticsWsEvent.LiveEvent>(extraBufferCapacity = 64)
    val liveEvents: SharedFlow<AnalyticsWsEvent.LiveEvent> = _liveEvents.asSharedFlow()

    private val _events = MutableStateFlow<AnalyticsWsEvent>(AnalyticsWsEvent.Disconnected)
    val events: StateFlow<AnalyticsWsEvent> = _events.asStateFlow()

    fun connect(url: String) {

        if (secureStorage.getStringSafe(SecureStorage.KEY_AUTH_TOKEN).isNullOrBlank()) {
            _events.value = AnalyticsWsEvent.Error("Missing auth token — connect after login")
            return
        }
        targetUrl = url
        scope = appScope
        reconnectAttempt = 0
        doConnect()
    }

    private fun doConnect() {
        if (webSocket != null) return
        _events.value = AnalyticsWsEvent.Connecting

        val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
        val request = Request.Builder()
            .url(targetUrl)
            .apply {
                if (token != null) addHeader("Authorization", "Bearer $token")
            }
            .build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d("AnalyticsWS", "Connected to Live Analytics")
                reconnectAttempt = 0
                _events.value = AnalyticsWsEvent.Connected
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    val type = json.optString("type")
                    // Integration fix: answer server heartbeat so we're never force-dropped.
                    if (type == "ping") {
                        webSocket.send("{\"type\":\"pong\"}")
                        return
                    }
                    if (type == "LIVE_EVENT") {
                        val eventType = json.optString("event")
                        val productId = json.optString("product_id")
                        val count = json.optInt("count_increment", 1).coerceAtLeast(1)
                        val ev = AnalyticsWsEvent.LiveEvent(eventType, productId, count)

                        _liveEvents.tryEmit(ev)
                        _events.value = ev
                    } else if (type == "connected") {
                        _events.value = AnalyticsWsEvent.Connected
                    }
                } catch (e: Exception) {
                    Log.e("AnalyticsWS", "JSON Parse Error: ${e.message}")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e("AnalyticsWS", "Connection failed: ${t.message}")
                this@AnalyticsWebSocketClient.webSocket = null
                if (response?.code == 401) {
                    _events.value = AnalyticsWsEvent.AuthExpired
                    return
                }
                _events.value = AnalyticsWsEvent.Error(t.message ?: "Connection failed")
                scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d("AnalyticsWS", "Connection closed: $code $reason")
                this@AnalyticsWebSocketClient.webSocket = null
                if (code == 4401) {
                    _events.value = AnalyticsWsEvent.AuthExpired
                    return
                }
                _events.value = AnalyticsWsEvent.Disconnected
                if (code != 1000) scheduleReconnect()
            }
        }

        webSocket = client.newWebSocket(request, listener)
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        val delay = calculateBackoff()
        reconnectAttempt++
        Log.d("AnalyticsWS", "Reconnecting in ${delay}ms (attempt $reconnectAttempt)")
        reconnectJob = scope?.launch {
            delay(delay)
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
        webSocket?.close(1000, "User disconnected")
        webSocket = null
        reconnectAttempt = 0
        _events.value = AnalyticsWsEvent.Disconnected
    }
}
