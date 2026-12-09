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
    private var scope: CoroutineScope? = null
    @Volatile
    private var webSocket: WebSocket? = null
    @Volatile
    private var reconnectJob: Job? = null
    @Volatile
    private var backoffMs = 2_000L
    @Volatile
    private var shouldRun = false
    private val generation = java.util.concurrent.atomic.AtomicLong(0L)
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
        // Call events are multiplexed over ChatWebSocketClient's single /v1/ws connection
        // to avoid opening a duplicate WebSocket per user.
        shouldRun = true
    }
    fun stop() {
        shouldRun = false
        generation.incrementAndGet()
        try { reconnectJob?.cancel() } catch (_: Exception) {}
        try { webSocket?.close(1000, "app_stop") } catch (_: Exception) {}
        webSocket = null
    }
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
        val epoch = generation.incrementAndGet()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (epoch != generation.get()) return
                backoffMs = 2_000L
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (epoch != generation.get()) return
                handleMessage(webSocket, text)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (epoch != generation.get()) return
                if (response?.code == 401) {
                    CallSessionManager.postEvent(CallSessionManager.CallSignalEvent.AuthExpired)
                    return
                }
                scheduleReconnect(epoch)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (epoch != generation.get()) return
                if (code == 4401) {
                    CallSessionManager.postEvent(CallSessionManager.CallSignalEvent.AuthExpired)
                    return
                }
                scheduleReconnect(epoch)
            }
        })
    }
    private fun scheduleReconnect(epoch: Long) {
        if (!shouldRun || epoch != generation.get()) return
        reconnectJob?.cancel()
        reconnectJob = scope?.launch {
            delay(backoffMs + kotlin.random.Random.nextLong(0L, 1_000L))
            backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
            if (!shouldRun || epoch != generation.get()) return@launch
            connect()
        }
    }
    private fun handleMessage(source: WebSocket, text: String) {
        val event = try { JSONObject(text) } catch (e: Exception) { return }
        if (event.optString("type") == "ping") {
            try { source.send("{\"type\":\"pong\"}") } catch (_: Exception) {}
            return
        }
        handleJsonEvent(event)
    }
    fun handleJsonEvent(event: JSONObject) {
        // Guard (mirrors handleMessage's generation checks): after stop()
        // (logout) in-flight ChatWS frames must not mutate call state.
        // NOTE: connect()/scheduleReconnect below are legacy dead code —
        // start() intentionally never connects (events are multiplexed
        // over ChatWebSocketClient); scheduled for removal in cleanup.
        if (!shouldRun) return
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
                val cid = event.optLong("call_id", 0)
                CallSessionManager.postEvent(CallSessionManager.CallSignalEvent.PeerDeclined(cid))
                if (cid > 0 && CallSessionManager.session.value?.callId == cid) {
                    CallSessionManager.clear()
                }
            }
            "call_ended" -> {
                val cid = event.optLong("call_id", 0)
                CallSessionManager.postEvent(CallSessionManager.CallSignalEvent.PeerEnded(cid))
                if (cid > 0 && CallSessionManager.session.value?.callId == cid) {
                    CallSessionManager.clear()
                }
            }
            // The backend sweeper emits call_missed when the 60s ring expires.
            // This was unhandled, so an expired call only ended via the local
            // timer and was never surfaced as a missed call.
            "call_missed" -> {
                val cid = event.optLong("call_id", 0)
                CallSessionManager.postEvent(CallSessionManager.CallSignalEvent.PeerMissed(cid))
                if (cid > 0 && CallSessionManager.session.value?.callId == cid) {
                    CallSessionManager.clear()
                }
            }
            "call_failed" -> {
                val cid = event.optLong("call_id", 0)
                CallSessionManager.postEvent(
                    CallSessionManager.CallSignalEvent.CallFailed(
                        cid,
                        event.optString("reason", "")
                    )
                )
                if (cid > 0 && CallSessionManager.session.value?.callId == cid) {
                    CallSessionManager.clear()
                }
            }
        }
    }
}
