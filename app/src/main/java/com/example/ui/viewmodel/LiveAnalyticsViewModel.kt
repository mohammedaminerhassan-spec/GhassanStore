package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.websocket.AnalyticsWebSocketClient
import com.example.data.websocket.AnalyticsWsEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class LiveAnalyticsViewModel @Inject constructor(
    // P0 FIX: inject the app-singleton — manual construction created a SECOND
    // client + SECOND connection (duplicate traffic, double reconnect storms).
    private val wsClient: AnalyticsWebSocketClient
) : ViewModel() {
    
    private val _liveViews = MutableStateFlow(0)
    val liveViews: StateFlow<Int> = _liveViews.asStateFlow()
    
    private val _liveLikes = MutableStateFlow(0)
    val liveLikes: StateFlow<Int> = _liveLikes.asStateFlow()
    
    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    init {
        val base = com.example.BuildConfig.BASE_URL.trimEnd('/')
        val wsBase = when {
            base.startsWith("https://") -> base.replaceFirst("https://", "wss://")
            base.startsWith("http://") -> base.replaceFirst("http://", "ws://")
            else -> "wss://api.ghassanstore.ma"
        }
        val wsUrl = "$wsBase/api/v1/ws/analytics"
        wsClient.connect(wsUrl)

        // P0 FIX: consume BOTH the compat StateFlow and the lossless SharedFlow so
        // rapid VIEW+LIKE bursts never collapse (StateFlow conflates equal values).
        viewModelScope.launch {
            wsClient.liveEvents.collect { event ->
                when (event.eventType.lowercase()) {
                    "view", "click", "search", "purchase" -> _liveViews.update { it + event.count }
                    "favorite", "like" -> _liveLikes.update { it + event.count }
                    else -> _liveViews.update { it + event.count }
                }
            }
        }
        viewModelScope.launch {
            wsClient.events.collect { event ->
                when (event) {
                    is AnalyticsWsEvent.Connected -> _isConnected.value = true
                    is AnalyticsWsEvent.Disconnected, is AnalyticsWsEvent.Error -> _isConnected.value = false
                    // LiveEvent counting lives in the liveEvents SharedFlow collector above
                    // (lossless). Ignore here to avoid double-counting the same tick.
                    is AnalyticsWsEvent.LiveEvent -> { /* counted above */ }
                    else -> {}
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        // The wsClient is app-scoped (singleton). Disconnecting here would kill
        // analytics for the entire app, not just this ViewModel. viewModelScope
        // collectors are cancelled automatically on clear — no explicit disconnect.
    }
}
