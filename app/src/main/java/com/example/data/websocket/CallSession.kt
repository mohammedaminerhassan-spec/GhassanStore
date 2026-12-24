package com.example.data.websocket

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * In-memory state for 1-1 WebRTC calls. Signaling frames arrive over the
 * chat WebSocket (forwarded by the Rust backend) and, when the app is in
 * the background, via FCM data messages.
 */
object CallSession {
    data class Incoming(
        val callId: String,
        val peerId: String,
        val peerName: String,
        val peerInitial: String,
        val isVideo: Boolean,
        val channel: String
    )

    data class Signal(
        val callId: String,
        val signalType: String,
        val payload: JSONObject
    )

    private val _incoming = MutableStateFlow<Incoming?>(null)
    val incoming: StateFlow<Incoming?> = _incoming.asStateFlow()

    private val _signals = MutableSharedFlow<Signal>(extraBufferCapacity = 64)
    val signals: SharedFlow<Signal> = _signals.asSharedFlow()

    // Buffer early signals (offer / ICE candidates) that arrive before CallScreen
    // opens so accepted calls don't miss the peer's SDP offer.
    private val pendingSignals = java.util.concurrent.ConcurrentHashMap<String, ArrayDeque<Signal>>()

    fun drainPendingSignals(callId: String): List<Signal> {
        val queue = pendingSignals.remove(callId) ?: return emptyList()
        synchronized(queue) {
            return queue.toList().also { queue.clear() }
        }
    }

    fun onSignalFrame(json: JSONObject) {
        val signalType = json.optString("signalType", "")
        val callId = json.optString("callId", "").ifBlank { json.optString("call_id", "") }
        if (signalType == "call_incoming") {
            val payload = json.optJSONObject("payload") ?: JSONObject()
            val name = json.optString("fromUserName", "")
                .ifBlank { payload.optString("fromUserName", "User") }
            setIncoming(
                Incoming(
                    callId = callId.ifBlank { payload.optString("callId", "") },
                    peerId = json.optString("fromUserId", ""),
                    peerName = name,
                    peerInitial = name.firstOrNull()?.toString() ?: "?",
                    isVideo = json.optString("callType", "").equals("video", true) ||
                        payload.optString("callType", "").equals("video", true),
                    channel = json.optString("roomName", "")
                        .ifBlank { payload.optString("roomName", "") }
                )
            )
        } else if (signalType.isNotBlank()) {
            val sig = Signal(
                callId = callId,
                signalType = signalType,
                payload = json.optJSONObject("payload") ?: JSONObject()
            )
            if (callId.isNotBlank() && _signals.subscriptionCount.value == 0) {
                val queue = pendingSignals.getOrPut(callId) { ArrayDeque() }
                synchronized(queue) {
                    if (queue.size >= 64) queue.removeFirst()
                    queue.addLast(sig)
                }
                return
            }
            val emitted = _signals.tryEmit(sig)
            if (!emitted) {
                android.util.Log.w(
                    "CallSession",
                    "signal dropped (buffer full): type=$signalType callId=$callId"
                )
            }
        }
    }

    fun setIncoming(incoming: Incoming) {
        if (_incoming.value?.callId != incoming.callId) {
            _incoming.value = incoming
        }
    }

    fun clearIncoming(callId: String? = null) {
        if (callId == null || _incoming.value?.callId == callId) {
            _incoming.value = null
        }
        if (callId != null) {
            pendingSignals.remove(callId)
        } else {
            pendingSignals.clear()
        }
    }
}
