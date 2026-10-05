package com.example.domain.repository.ai

import com.example.domain.model.ai.DashboardOverview

interface IDashboardAnalyticsRepository {
    suspend fun getOverview(period: String): Result<DashboardOverview>
}
