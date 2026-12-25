package com.ghassanstore.app.ui.state
import com.ghassanstore.app.domain.model.ai.DashboardOverview
data class DashboardUiState(
    val isLoading: Boolean = false,
    val overview: DashboardOverview? = null,
    val error: String? = null
)
