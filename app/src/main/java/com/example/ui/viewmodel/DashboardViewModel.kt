package com.example.ui.viewmodel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
    private val repository: IDashboardAnalyticsRepository
) : ViewModel() {
    private val _state = MutableStateFlow(DashboardUiState())
    val state: StateFlow<DashboardUiState> = _state.asStateFlow()
    var currentPeriod: String = DEFAULT_PERIOD
        private set
    private var lastLoadAtMs = 0L
    private var loadJob: kotlinx.coroutines.Job? = null
    init {
        load(currentPeriod)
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
        // Cancel the previous request and re-check the period before writing:
        // a fast period switch used to let the older response land last and
        // overwrite the newer period's data.
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            repository.getOverview(period)
                .onSuccess { overview ->
                    if (period != currentPeriod) return@onSuccess
                    _state.update { it.copy(isLoading = false, overview = overview, error = null) }
                }
                .onFailure { e ->
                    if (period != currentPeriod) return@onFailure
                    _state.update { it.copy(isLoading = false, error = e.message) }
                }
        }
    }
    companion object {
        const val DEFAULT_PERIOD = "week"
        private const val LIVE_REFRESH_MIN_INTERVAL_MS = 5_000L
    }
}
