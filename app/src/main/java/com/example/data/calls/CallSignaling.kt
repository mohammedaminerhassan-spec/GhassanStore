package com.example.data.calls

import com.example.BuildConfig
import com.example.core.security.SecureStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// ─────────────────────────────────────────────────────────────────────────
// WebSocket client for call signaling: /v1/ws?token=<jwt>
// Receives call_incoming / call_accepted / call_declined / call_ended.
// Reconnects automatically with exponential backoff.
// ─────────────────────────────────────────────────────────────────────────
object CallSignaling {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var backoffMs = 2_000L
    private var shouldRun = false

    @Volatile
    private var secureStorage: SecureStorage? = null

    fun init(storage: SecureStorage) {
        secureStorage = storage
    }

    fun start() {
        shouldRun = true
        backoffMs = 2_000L
        connect()
    }

    fun stop() {
        shouldRun = false
        reconnectJob?.cancel()
        webSocket?.close(1000, "app_stop")
        webSocket = null
    }

    private fun connect() {
        if (!shouldRun) return
        val token = secureStorage?.getAuthToken()
        if (token.isNullOrEmpty()) {
            // Not logged in yet: retry later so we connect right after login
            // instead of dying silently.
            scheduleReconnect()
            return
        }

        val base = BuildConfig.BASE_URL
            .replace("https://", "wss://")
            .replace("http://", "ws://")
            .trimEnd('/')

        // JWT travels in the Authorization header — never in the URL, where it
        // would be recorded by proxies and tunnel access logs.
        val request = Request.Builder()
            .url("$base/v1/ws")
            .header("Authorization", "Bearer $token")
            .build()
        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                backoffMs = 2_000L
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                scheduleReconnect()
            }
        })
    }

    private fun scheduleReconnect() {
        if (!shouldRun) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
            connect()
        }
    }

    private fun handleMessage(text: String) {
        val event = try { JSONObject(text) } catch (e: Exception) { return }
        when (event.optString("type")) {
            "call_incoming" -> {
                val session = CallSessionManager.Session(
                    callId = event.optLong("call_id", 0),
                    channel = event.optString("channel", ""),
                    callType = event.optString("call_type", "voice"),
                    peerId = event.optLong("actor_id", 0),
                    peerName = event.optString("actor_name", ""),
                    peerAvatar = event.optString("actor_avatar", ""),
                    peerInitial = (event.optString("actor_name", "").takeIf { it.isNotBlank() }?.firstOrNull()?.toString() ?: "?"),
                    isOutgoing = false
                )
                if (session.callId > 0 && session.channel.isNotBlank()) {
                    CallSessionManager.startIncoming(session)
                }
            }
            "call_accepted" -> {
                CallSessionManager.postEvent(
                    CallSessionManager.CallSignalEvent.PeerAccepted(
                        callId = event.optLong("call_id", 0),
                        channel = event.optString("channel", "")
                    )
                )
            }
            "call_declined" -> {
                CallSessionManager.postEvent(
                    CallSessionManager.CallSignalEvent.PeerDeclined(event.optLong("call_id", 0))
                )
            }
            "call_ended" -> {
                CallSessionManager.postEvent(
                    CallSessionManager.CallSignalEvent.PeerEnded(event.optLong("call_id", 0))
                )
            }
        }
    }
}
