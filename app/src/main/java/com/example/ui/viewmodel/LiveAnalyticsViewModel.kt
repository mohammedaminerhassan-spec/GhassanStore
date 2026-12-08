package com.example.ui.viewmodel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.websocket.ChatWebSocketClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
@HiltViewModel
class LiveAnalyticsViewModel @Inject constructor(
    private val chatWsClient: ChatWebSocketClient
) : ViewModel() {
    private val _liveViews = MutableStateFlow(0)
    val liveViews: StateFlow<Int> = _liveViews.asStateFlow()
    private val _liveLikes = MutableStateFlow(0)
    val liveLikes: StateFlow<Int> = _liveLikes.asStateFlow()
    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()
    init {
        viewModelScope.launch {
            chatWsClient.liveEvents.collect { event ->
                when (event.eventType.lowercase()) {
                    "view", "click", "search", "purchase" -> _liveViews.update { it + event.count }
                    "favorite", "like" -> _liveLikes.update { it + event.count }
                    else -> Unit
                }
            }
        }
        viewModelScope.launch {
            chatWsClient.connectionState.collect { connected ->
                // "Live now" is a session window, not a lifetime total: a
                // dropped connection ends the window and the counters restart.
                if (!connected) {
                    _liveViews.value = 0
                    _liveLikes.value = 0
                }
                _isConnected.value = connected
            }
        }
    }
}
