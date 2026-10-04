package com.example.data.calls

import com.example.BuildConfig
import com.example.core.security.SecureStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

object CallSignaling {

    // F-12 fix: no longer a detached CoroutineScope(SupervisorJob()). The scope
    // is provided by the caller (injected ApplicationScope) so it is properly
    // cancelled on logout/process death.
    private var scope: CoroutineScope? = null

    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var backoffMs = 2_000L
    private var shouldRun = false

    @Volatile
    private var secureStorage: SecureStorage? = null

    @Volatile
    private var httpClient: OkHttpClient? = null

    fun init(storage: SecureStorage, client: OkHttpClient, appScope: CoroutineScope) {
        secureStorage = storage
        httpClient = client
        scope = appScope
    }

    fun start() {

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
        try { reconnectJob?.cancel() } catch (_: Exception) {}
        try { webSocket?.close(1000, "app_stop") } catch (_: Exception) {}
        webSocket = null
    }

    // P0 FIX: logout leak — statics held across logout kept old token/client.
    fun logout() {
        stop()
        secureStorage = null
        httpClient = null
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
        reconnectJob = scope?.launch {

            delay(backoffMs + kotlin.random.Random.nextLong(0L, 1_000L))
            backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
            connect()
        }
    }

    private fun handleMessage(text: String) {
        val event = try { JSONObject(text) } catch (e: Exception) { return }
        when (event.optString("type")) {
            // Integration fix: answer server heartbeat so the connection stays alive.
            "ping" -> {
                webSocket?.send("{\"type\":\"pong\"}")
            }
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
