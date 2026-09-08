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

// ─────────────────────────────────────────────────────────────────────────
// WebSocket client for call signaling: /v1/ws?token=<jwt>
// Receives call_incoming / call_accepted / call_declined / call_ended.
// Reconnects automatically with exponential backoff.
// ─────────────────────────────────────────────────────────────────────────
object CallSignaling {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var backoffMs = 2_000L
    private var shouldRun = false

    @Volatile
    private var secureStorage: SecureStorage? = null

    @Volatile
    private var httpClient: OkHttpClient? = null

    fun init(storage: SecureStorage, client: OkHttpClient) {
        secureStorage = storage
        httpClient = client
    }

    fun start() {
        // Idempotent: login (AuthViewModel) + session-observer (MainActivity)
        // kay3ayto bjoj — bla had guard kan kaytsawb 2 sockets w leak.
        // Kansdo l9dim w kan-cancel reconnect 9bel ma nconnectiw jdid.
        try { webSocket?.close(1000, "restart") } catch (_: Exception) {}
        webSocket = null
        reconnectJob?.cancel()
        reconnectJob = null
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
        val token = secureStorage?.getString(SecureStorage.KEY_AUTH_TOKEN)
        if (token.isNullOrEmpty()) return
        val client = httpClient ?: return

        val base = BuildConfig.BASE_URL
            .replace("https://", "wss://")
            .replace("http://", "ws://")
            .trimEnd('/')
        val url = "$base/v1/ws"

        // Keep JWT out of the WebSocket URL so reverse-proxy/access logs cannot capture it.
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                backoffMs = 2_000L
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (response?.code == 401) {
                    CallSessionManager.postEvent(CallSessionManager.CallSignalEvent.AuthExpired)
                    return
                }
                scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (code == 4401) {
                    CallSessionManager.postEvent(CallSessionManager.CallSignalEvent.AuthExpired)
                    return
                }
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
                    peerId = event.optString("actor_id", ""),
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
