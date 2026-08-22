package com.example.data.websocket

import android.util.Log
import com.example.core.security.SecureStorage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

sealed class AnalyticsWsEvent {
    object Connecting : AnalyticsWsEvent()
    object Connected : AnalyticsWsEvent()
    data class LiveEvent(val eventType: String, val productId: String, val count: Int) : AnalyticsWsEvent()
    data class Error(val message: String) : AnalyticsWsEvent()
    object Disconnected : AnalyticsWsEvent()
}

@Singleton
class AnalyticsWebSocketClient @Inject constructor(
    private val secureStorage: SecureStorage
) {
    // Dedicated client: WebSockets need ping frames to survive NAT timeouts.
    private val client: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(30, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var scope: CoroutineScope? = null
    private var targetUrl: String = ""
    private var reconnectAttempt = 0
    private val maxReconnectDelay = 30_000L
    @Volatile private var disconnectedByUser = false

    // SharedFlow (not StateFlow): consecutive identical LiveEvents must not be conflated away.
    private val _events = MutableSharedFlow<AnalyticsWsEvent>(replay = 1, extraBufferCapacity = 64)
    val events: SharedFlow<AnalyticsWsEvent> = _events.asSharedFlow()

    fun connect(url: String, coroutineScope: CoroutineScope) {
        targetUrl = url
        scope = coroutineScope
        reconnectAttempt = 0
        disconnectedByUser = false
        doConnect()
    }

    private fun doConnect() {
        if (webSocket != null) return
        _events.tryEmit(AnalyticsWsEvent.Connecting)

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
                _events.tryEmit(AnalyticsWsEvent.Connected)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    if (json.optString("type") == "LIVE_EVENT") {
                        val eventType = json.optString("event")
                        val productId = json.optString("product_id")
                        val count = json.optInt("count_increment", 1)
                        _events.tryEmit(AnalyticsWsEvent.LiveEvent(eventType, productId, count))
                    }
                } catch (e: Exception) {
                    Log.e("AnalyticsWS", "JSON Parse Error: ${e.message}")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e("AnalyticsWS", "Connection failed: ${t.message}")
                this@AnalyticsWebSocketClient.webSocket = null
                _events.tryEmit(AnalyticsWsEvent.Error(t.message ?: "Connection failed"))
                if (!disconnectedByUser) scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d("AnalyticsWS", "Connection closed: $code $reason")
                this@AnalyticsWebSocketClient.webSocket = null
                _events.tryEmit(AnalyticsWsEvent.Disconnected)
                if (code != 1000 && !disconnectedByUser) scheduleReconnect()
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
        disconnectedByUser = true
        reconnectJob?.cancel()
        reconnectJob = null
        webSocket?.close(1000, "User disconnected")
        webSocket = null
        reconnectAttempt = 0
        _events.tryEmit(AnalyticsWsEvent.Disconnected)
    }
}