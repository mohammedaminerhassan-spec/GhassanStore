package com.ghassanstore.app.domain.repository.ai
import com.ghassanstore.app.core.domain.Result
import com.ghassanstore.app.domain.model.ai.DashboardOverview
interface IDashboardAnalyticsRepository {
    suspend fun getOverview(period: String): Result<DashboardOverview>
}
