package com.example.data.calls

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

// ─────────────────────────────────────────────────────────────────────────
// Central call state shared between the FCM service, the WS signaling client
// and the call screens (voice/video/incoming overlay).
// ─────────────────────────────────────────────────────────────────────────
object CallSessionManager {

    enum class State { IDLE, RINGING, CONNECTED }

    data class Session(
        val callId: Long = 0,
        val channel: String = "",
        val callType: String = "voice",
        val peerId: String = "",
        val peerName: String = "",
        val peerInitial: String = "",
        val peerAvatar: String = "",
        val isOutgoing: Boolean = false,
        val autoAccept: Boolean = false
    )

    sealed interface CallSignalEvent {
        data class IncomingCall(val session: Session) : CallSignalEvent
        data class PeerAccepted(val callId: Long, val channel: String) : CallSignalEvent
        data class PeerDeclined(val callId: Long) : CallSignalEvent
        data class PeerEnded(val callId: Long) : CallSignalEvent
        data class CallFailed(val callId: Long, val reason: String) : CallSignalEvent
        object AuthExpired : CallSignalEvent
    }

    private val _session = MutableStateFlow<Session?>(null)
    val session: StateFlow<Session?> = _session.asStateFlow()

    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _events = MutableSharedFlow<CallSignalEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<CallSignalEvent> = _events.asSharedFlow()

    fun startOutgoing(session: Session) {
        _session.value = session.copy(isOutgoing = true)
        _state.value = State.RINGING
    }

    fun startIncoming(session: Session) {
        _session.value = session.copy(isOutgoing = false)
        _state.value = State.RINGING
        _events.tryEmit(CallSignalEvent.IncomingCall(session.copy(isOutgoing = false)))
    }

    fun markConnected() {
        _state.value = State.CONNECTED
    }

    fun postEvent(event: CallSignalEvent) {
        _events.tryEmit(event)
    }

    fun clear() {
        _session.value = null
        _state.value = State.IDLE
    }
}
