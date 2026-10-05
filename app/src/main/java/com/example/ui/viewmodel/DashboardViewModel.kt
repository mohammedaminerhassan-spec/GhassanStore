package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.websocket.AnalyticsWebSocketClient
import com.example.domain.repository.ai.IDashboardAnalyticsRepository
import com.example.ui.state.DashboardUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val repository: IDashboardAnalyticsRepository,
    private val analyticsWsClient: AnalyticsWebSocketClient
) : ViewModel() {

    private val _state = MutableStateFlow(DashboardUiState())
    val state: StateFlow<DashboardUiState> = _state.asStateFlow()

    var currentPeriod: String = DEFAULT_PERIOD
        private set

    private var lastLoadAtMs = 0L

    init {
        load(currentPeriod)
        viewModelScope.launch {
            analyticsWsClient.liveEvents.collect {
                val now = System.currentTimeMillis()
                if (now - lastLoadAtMs >= LIVE_REFRESH_MIN_INTERVAL_MS) {
                    load(currentPeriod, silent = true)
                }
            }
        }
    }

    fun onPeriodChanged(period: String) {
        if (period == currentPeriod && _state.value.overview != null) return
        currentPeriod = period
        load(period)
    }

    fun refresh() {
        load(currentPeriod)
    }

    private fun load(period: String, silent: Boolean = false) {
        lastLoadAtMs = System.currentTimeMillis()
        if (!silent) _state.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch {
            repository.getOverview(period)
                .onSuccess { overview ->
                    _state.update { it.copy(isLoading = false, overview = overview, error = null) }
                }
                .onFailure { e ->
                    _state.update { it.copy(isLoading = false, error = e.message) }
                }
        }
    }

    companion object {
        const val DEFAULT_PERIOD = "week"
        private const val LIVE_REFRESH_MIN_INTERVAL_MS = 5_000L
    }
}
