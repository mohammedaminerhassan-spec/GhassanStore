package com.example.ui.state

import com.example.domain.model.ai.DashboardOverview

data class DashboardUiState(
    val isLoading: Boolean = false,
    val overview: DashboardOverview? = null,
    val error: String? = null
)
