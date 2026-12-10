package com.example.data.calls
import com.example.core.security.SecureStorage
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient
import org.json.JSONObject
object CallSignaling {
    private var scope: CoroutineScope? = null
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
        // Call events are multiplexed over ChatWebSocketClient's single
        // /api/v1/ws/chat connection (see ChatWebSocketClient routing of
        // call_* frames into handleJsonEvent) to avoid a duplicate socket.
        // The legacy dedicated-socket connect()/reconnect loop that used to
        // live here was dead code (start() never connected) and is removed.
        if (secureStorage == null || httpClient == null || scope == null) return
        shouldRun = true
    }
    fun stop() {
        shouldRun = false
        generation.incrementAndGet()
    }
    fun logout() {
        stop()
        secureStorage = null
        httpClient = null
    }
    fun handleJsonEvent(event: JSONObject) {
        // Guard: after stop() (logout) in-flight ChatWS frames must not
        // mutate call state. Generation is bumped by stop() but frames
        // arrive via ChatWebSocketClient without CallSignaling's epoch, so
        // shouldRun is the gate here.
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
