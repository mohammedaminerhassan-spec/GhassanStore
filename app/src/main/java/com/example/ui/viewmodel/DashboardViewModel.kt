package com.example.ui.viewmodel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.domain.Result
import com.example.domain.repository.ai.IDashboardAnalyticsRepository
import com.example.ui.state.DashboardUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.example.ui.state.userErrorString
@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val repository: IDashboardAnalyticsRepository,
    private val savedStateHandle: androidx.lifecycle.SavedStateHandle
) : ViewModel() {
    private val _state = MutableStateFlow(DashboardUiState())
    val state: StateFlow<DashboardUiState> = _state.asStateFlow()
    var currentPeriod: String = savedStateHandle["period"] ?: DEFAULT_PERIOD
        private set
    private var loadJob: kotlinx.coroutines.Job? = null
    init {
        load(currentPeriod)
    }
    fun onPeriodChanged(period: String) {
        if (period == currentPeriod && _state.value.overview != null) return
        currentPeriod = period
        savedStateHandle["period"] = period
        load(period)
    }
    fun refresh() {
        load(currentPeriod)
    }
    private fun load(period: String, silent: Boolean = false) {
        if (!silent) _state.update { it.copy(isLoading = true, error = null) }
        // Cancel the previous request and re-check the period before writing:
        // a fast period switch used to let the older response land last and
        // overwrite the newer period's data.
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            // Core Result (Success/Error): HTTP code survives via
            // AppError.Network.ServerError, so userErrorString(AppError)
            // keeps the 404-vs-offline distinction the UI contract needs.
            when (val result = repository.getOverview(period)) {
                is Result.Success -> {
                    if (period != currentPeriod) return@launch
                    _state.update { it.copy(isLoading = false, overview = result.data, error = null) }
                }
                is Result.Error -> {
                    if (period != currentPeriod) return@launch
                    _state.update { it.copy(isLoading = false, error = userErrorString(result.error)) }
                }
            }
        }
    }
    companion object {
        const val DEFAULT_PERIOD = "week"
    }
}
