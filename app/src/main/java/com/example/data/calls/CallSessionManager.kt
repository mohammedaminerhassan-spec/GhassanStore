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
        data class IncomingCall(val session: Session) : CallSignalEvent
        data class PeerAccepted(val callId: Long, val channel: String) : CallSignalEvent
        data class PeerDeclined(val callId: Long) : CallSignalEvent
        data class PeerEnded(val callId: Long) : CallSignalEvent
        data class PeerMissed(val callId: Long) : CallSignalEvent
        data class CallFailed(val callId: Long, val reason: String) : CallSignalEvent
        object AuthExpired : CallSignalEvent
    }
    private val _session = MutableStateFlow<Session?>(null)
    val session: StateFlow<Session?> = _session.asStateFlow()
    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state.asStateFlow()
    private val _events = MutableSharedFlow<CallSignalEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<CallSignalEvent> = _events.asSharedFlow()
    // M7: transitions are invoked from OkHttp WS threads, the FCM thread and
    // the UI thread concurrently; the check-then-set in startIncoming raced
    // (double-ring / lost clear). All session+state mutations take this lock.
    private val lock = Any()
    fun startOutgoing(session: Session) {
        synchronized(lock) {
            _session.value = session.copy(isOutgoing = true)
            _state.value = State.RINGING
            armRingingTimeout(session.callId)
        }
    }
    /** Returns false when another call is already in progress (busy). */
    fun startIncoming(session: Session): Boolean = synchronized(lock) {
        val current = _session.value
        if (_state.value != State.IDLE && current != null && current.callId != session.callId) {
            postEvent(CallSignalEvent.CallFailed(session.callId, "busy"))
            return false
        }
        if (current != null && current.callId == session.callId &&
            (_state.value == State.RINGING || _state.value == State.CONNECTED)
        ) {
            // Same call delivered twice (FCM + WS): keep the existing session
            // instead of overwriting it (a WS copy with autoAccept=false must
            // not clobber an FCM accept-action session). Only upgrade when the
            // duplicate carries autoAccept (the user's accept tap).
            if (!current.autoAccept && session.autoAccept && _state.value == State.RINGING) {
                _session.value = session.copy(isOutgoing = false)
                postEvent(CallSignalEvent.IncomingCall(session.copy(isOutgoing = false)))
            }
            return true
        }
        _session.value = session.copy(isOutgoing = false)
        _state.value = State.RINGING
        armRingingTimeout(session.callId)
        postEvent(CallSignalEvent.IncomingCall(session.copy(isOutgoing = false)))
        return true
    }
    fun markConnected() {
        synchronized(lock) {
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
    // Voice<->video switch keeps the SAME call but recreates the screen. The
    // outgoing screen must not clear the session while the incoming one takes
    // over. Time-bounded instead of consumed on purpose: the old screen is
    // disposed after the navigation transition, which can be later than the
    // new screen's first composition.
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
                postEvent(CallSignalEvent.PeerEnded(callId))
                clear()
            }
        }
    }
}
