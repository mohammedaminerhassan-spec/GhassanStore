package com.example.data.calls
import com.example.core.security.SecureStorage
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient
import org.json.JSONObject
object CallSignaling {
    @Volatile
    private var shouldRun = false
    // L-5: dead scaffolding removed — scope/secureStorage/httpClient fields
    // were stored by init() and read only by start()'s null-gate, and the
    // generation counter was incremented by stop() but never read anywhere
    // (grep-proof: no reader). Only the initialized flag remains.
    @Volatile
    private var initialized = false
    fun init(storage: SecureStorage, client: OkHttpClient, appScope: CoroutineScope) {
        // Signature kept unchanged for the MainActivity call site (F-owned
        // file passes all three): multiplexing over ChatWebSocketClient
        // means no own socket/scope/storage is needed anymore, so the
        // params are intentionally not stored.
        initialized = true
    }
    fun start() {
        // Call events are multiplexed over ChatWebSocketClient's single
        // /api/v1/ws/chat connection (see ChatWebSocketClient routing of
        // call_* frames into handleJsonEvent) to avoid a duplicate socket.
        // The legacy dedicated-socket connect()/reconnect loop that used to
        // live here was dead code (start() never connected) and is removed.
        if (!initialized) return
        shouldRun = true
    }
    fun stop() {
        shouldRun = false
    }
    fun logout() {
        stop()
        initialized = false
    }
    fun handleJsonEvent(event: JSONObject) {
        // Guard: after stop() (logout) in-flight ChatWS frames must not
        // mutate call state — shouldRun is the gate here (L-5: the old
        // generation counter was never read, frames carry no epoch).
        if (!shouldRun) return
        // H-1: never clear() the session here. Clearing before the collecting
        // screen sees PeerDeclined/PeerEnded/PeerMissed/CallFailed raced the
        // screen's own endCallLocally teardown (callId already gone). The
        // screen clears after handling the event; CallSessionManager's
        // ringing-timeout timer is the backstop if no screen is collecting.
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
            }
            "call_ended" -> {
                val cid = event.optLong("call_id", 0)
                CallSessionManager.postEvent(CallSessionManager.CallSignalEvent.PeerEnded(cid))
            }
            // The backend sweeper emits call_missed when the 60s ring expires.
            // This was unhandled, so an expired call only ended via the local
            // timer and was never surfaced as a missed call.
            "call_missed" -> {
                val cid = event.optLong("call_id", 0)
                CallSessionManager.postEvent(CallSessionManager.CallSignalEvent.PeerMissed(cid))
            }
            "call_failed" -> {
                val cid = event.optLong("call_id", 0)
                CallSessionManager.postEvent(
                    CallSessionManager.CallSignalEvent.CallFailed(
                        cid,
                        event.optString("reason", "")
                    )
                )
            }
        }
    }
}
