package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.websocket.AnalyticsWebSocketClient
import com.example.data.websocket.AnalyticsWsEvent
import com.example.core.security.SecureStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class LiveAnalyticsViewModel @Inject constructor(
    private val secureStorage: SecureStorage
) : ViewModel() {
    
    private val wsClient = AnalyticsWebSocketClient(secureStorage)
    
    private val _liveViews = MutableStateFlow(0)
    val liveViews: StateFlow<Int> = _liveViews.asStateFlow()
    
    private val _liveLikes = MutableStateFlow(0)
    val liveLikes: StateFlow<Int> = _liveLikes.asStateFlow()
    
    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    init {
        val base = com.example.BuildConfig.BASE_URL.trimEnd('/')
        val wsUrl = base.replace("https://", "wss://").replace("http://", "ws://") + "/api/v1/ws/analytics"
        wsClient.connect(wsUrl, viewModelScope)
        
        viewModelScope.launch {
            wsClient.events.collect { event ->
                when (event) {
                    is AnalyticsWsEvent.Connected -> _isConnected.value = true
                    is AnalyticsWsEvent.Disconnected, is AnalyticsWsEvent.Error -> _isConnected.value = false
                    is AnalyticsWsEvent.LiveEvent -> {
                        // Increment live stats based on incoming WebSocket events
                        if (event.eventType == "VIEW") {
                            _liveViews.value += event.count
                        } else if (event.eventType == "LIKE") {
                            _liveLikes.value += event.count
                        }
                    }
                    else -> {}
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        wsClient.disconnect()
    }
}
