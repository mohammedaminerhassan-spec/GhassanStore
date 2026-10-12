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
    private var generation = 0L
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
        if (url.isBlank()) {
            _events.value = AnalyticsWsEvent.Error("Missing websocket url")
            return
        }
        val urlChanged = targetUrl != url
        targetUrl = url
        scope = appScope
        if (urlChanged && webSocket != null) {
            generation++
            reconnectJob?.cancel()
            reconnectJob = null
            try { webSocket?.close(1000, "endpoint changed") } catch (_: Exception) {}
            webSocket = null
        }
        reconnectAttempt = 0
        doConnect()
    }

    private fun doConnect() {
        if (webSocket != null) return
        val url = targetUrl
        if (url.isBlank()) return
        _events.value = AnalyticsWsEvent.Connecting

        val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
        val request = Request.Builder()
            .url(url)
            .apply {
                if (token != null) addHeader("Authorization", "Bearer $token")
            }
            .build()
        val epoch = ++generation
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (epoch != generation) {
                    try { webSocket.close(1000, "stale") } catch (_: Exception) {}
                    return
                }
                Log.d("AnalyticsWS", "Connected to Live Analytics")
                reconnectAttempt = 0
                _events.value = AnalyticsWsEvent.Connected
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (epoch != generation) return
                try {
                    val json = JSONObject(text)
                    val type = json.optString("type")
                    if (type == "ping") {
                        try { webSocket.send("{\"type\":\"pong\"}") } catch (_: Exception) {}
                        return
                    }
                    if (type == "LIVE_EVENT") {
                        val eventType = json.optString("event")
                        val productId = json.optString("product_id")
                        val count = json.optInt("count_increment", 1).coerceAtLeast(1)
                        _liveEvents.tryEmit(AnalyticsWsEvent.LiveEvent(eventType, productId, count))
                    } else if (type == "connected") {
                        _events.value = AnalyticsWsEvent.Connected
                    }
                } catch (e: Exception) {
                    Log.e("AnalyticsWS", "JSON Parse Error: ${e.message}")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (epoch != generation) return
                Log.e("AnalyticsWS", "Connection failed: ${t.message}")
                this@AnalyticsWebSocketClient.webSocket = null
                if (response?.code == 401) {
                    _events.value = AnalyticsWsEvent.AuthExpired
                    return
                }
                _events.value = AnalyticsWsEvent.Error(t.message ?: "Connection failed")
                scheduleReconnect(epoch)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (epoch != generation) return
                Log.d("AnalyticsWS", "Connection closed: $code $reason")
                this@AnalyticsWebSocketClient.webSocket = null
                if (code == 4401) {
                    _events.value = AnalyticsWsEvent.AuthExpired
                    return
                }
                _events.value = AnalyticsWsEvent.Disconnected
                if (code != 1000) scheduleReconnect(epoch)
            }
        }

        webSocket = client.newWebSocket(request, listener)
    }

    private fun scheduleReconnect(epoch: Long) {
        reconnectJob?.cancel()
        val delay = calculateBackoff()
        reconnectAttempt++
        Log.d("AnalyticsWS", "Reconnecting in ${delay}ms (attempt $reconnectAttempt)")
        reconnectJob = scope?.launch {
            delay(delay)
            if (epoch != generation) return@launch
            doConnect()
        }
    }

    private fun calculateBackoff(): Long {
        val base = 1_000L
        val exponential = base * (1L shl reconnectAttempt.coerceAtMost(5))
        return exponential.coerceAtMost(maxReconnectDelay)
    }

    fun disconnect() {
        generation++
        reconnectJob?.cancel()
        reconnectJob = null
        try { webSocket?.close(1000, "User disconnected") } catch (_: Exception) {}
        webSocket = null
        reconnectAttempt = 0
        _events.value = AnalyticsWsEvent.Disconnected
    }
}