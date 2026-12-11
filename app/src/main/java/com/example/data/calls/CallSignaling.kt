package com.example.data.calls
import com.example.core.security.SecureStorage
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient
import org.json.JSONObject
object CallSignaling {
    @Volatile
    private var shouldRun = false
    @Volatile
    private var initialized = false
    fun init(storage: SecureStorage, client: OkHttpClient, appScope: CoroutineScope) {
        initialized = true
    }
    fun start() {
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
            }
            "call_ended" -> {
                val cid = event.optLong("call_id", 0)
                CallSessionManager.postEvent(CallSessionManager.CallSignalEvent.PeerEnded(cid))
            }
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
