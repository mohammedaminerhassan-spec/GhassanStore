package com.example.data.calls
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
        data class PeerAccepted(val callId: Long, val channel: String) : CallSignalEvent
        data class PeerDeclined(val callId: Long) : CallSignalEvent
        data class PeerEnded(val callId: Long) : CallSignalEvent
        data class PeerMissed(val callId: Long) : CallSignalEvent
        data class CallFailed(val callId: Long, val reason: String) : CallSignalEvent
    }
    private val _session = MutableStateFlow<Session?>(null)
    val session: StateFlow<Session?> = _session.asStateFlow()
    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state.asStateFlow()
    private val _events = MutableSharedFlow<CallSignalEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<CallSignalEvent> = _events.asSharedFlow()
    private val lock = Any()
    fun startOutgoing(session: Session): Boolean = synchronized(lock) {
        val current = _session.value
        if (_state.value != State.IDLE && current != null && current.callId != session.callId) {
            postEvent(CallSignalEvent.CallFailed(session.callId, "busy"))
            return false
        }
        if (current != null && current.callId == session.callId &&
            (_state.value == State.RINGING || _state.value == State.CONNECTED)
        ) {
            return true
        }
        _session.value = session.copy(isOutgoing = true)
        _state.value = State.RINGING
        armRingingTimeout(session.callId)
        true
    }
    fun startIncoming(session: Session): Boolean = synchronized(lock) {
        val current = _session.value
        if (_state.value != State.IDLE && current != null && current.callId != session.callId) {
            postEvent(CallSignalEvent.CallFailed(session.callId, "busy"))
            scope.launch {
                try { CallRepository.respond(session.callId, false) } catch (_: Exception) {}
            }
            return false
        }
        if (current != null && current.callId == session.callId &&
            (_state.value == State.RINGING || _state.value == State.CONNECTED)
        ) {
            if (!current.autoAccept && session.autoAccept && _state.value == State.RINGING) {
                _session.value = session.copy(isOutgoing = false)
            }
            return true
        }
        _session.value = session.copy(isOutgoing = false)
        _state.value = State.RINGING
        armRingingTimeout(session.callId)
        return true
    }
    fun markConnected(callId: Long) {
        synchronized(lock) {
            if (_session.value?.callId != callId) return
            if (_state.value != State.RINGING) return
            ringingTimeout?.cancel()
            ringingTimeout = null
            _state.value = State.CONNECTED
        }
    }
    fun markConnected() {
        synchronized(lock) {
            if (_session.value == null) return
            ringingTimeout?.cancel()
            ringingTimeout = null
            _state.value = State.CONNECTED
        }
    }
    fun postEvent(event: CallSignalEvent) {
        if (!_events.tryEmit(event)) {
            android.util.Log.w("CallSessionManager", "dropped call event (no collector): $event")
        }
    }
    fun clear() {
        synchronized(lock) {
            ringingTimeout?.cancel()
            ringingTimeout = null
            _session.value = null
            _state.value = State.IDLE
        }
    }
    @Volatile private var handoffAtMs = 0L
    fun beginHandoff() { handoffAtMs = System.currentTimeMillis() }
    fun isHandoffActive(): Boolean = System.currentTimeMillis() - handoffAtMs < 5_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var ringingTimeout: Job? = null
    private fun armRingingTimeout(callId: Long) {
        ringingTimeout?.cancel()
        ringingTimeout = scope.launch {
            delay(60_000L)
            if (_state.value == State.RINGING && _session.value?.callId == callId) {
                if (_session.value?.isOutgoing == false) {
                    postEvent(CallSignalEvent.PeerMissed(callId))
                } else {
                    postEvent(CallSignalEvent.PeerEnded(callId))
                }
                clear()
            }
        }
    }
}
