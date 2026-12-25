package com.ghassanstore.app.data.ai.repository
import com.ghassanstore.app.core.domain.AppError
import com.ghassanstore.app.core.domain.Result
import com.ghassanstore.app.data.ai.dto.DashboardOverviewDto
import com.ghassanstore.app.data.ai.remote.AiApiService
import com.ghassanstore.app.domain.model.ai.DashboardGrowth
import com.ghassanstore.app.domain.model.ai.DashboardOverview
import com.ghassanstore.app.domain.model.ai.DashboardPoint
import com.ghassanstore.app.domain.model.ai.DashboardRates
import com.ghassanstore.app.domain.model.ai.DashboardTopProduct
import com.ghassanstore.app.domain.model.ai.DashboardTotals
import com.ghassanstore.app.domain.repository.ai.IDashboardAnalyticsRepository
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
class DashboardAnalyticsRepositoryImpl @Inject constructor(
    private val aiApiService: AiApiService
) : IDashboardAnalyticsRepository {
    override suspend fun getOverview(period: String): Result<DashboardOverview> {
        return try {
            val response = aiApiService.getDashboardOverview(period)
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.Success(body.toDomain())
            } else if (!response.isSuccessful) {
                Result.Error(AppError.Network.ServerError(response.code(), response.message()))
            } else {
                Result.Error(AppError.Unknown(IllegalStateException("analytics_empty_body")))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(AppError.Unknown(e))
        }
    }
    private fun DashboardOverviewDto.toDomain() = DashboardOverview(
        period = period,
        totals = DashboardTotals(
            views = totals.views,
            clicks = totals.clicks,
            favorites = totals.favorites,
            orders = totals.orders,
            revenue = totals.revenue,
            currency = totals.currency,
            products = totals.products,
            activeProducts = totals.active_products,
            newProducts = totals.new_products
        ),
        rates = DashboardRates(ctr = rates.ctr, conversion = rates.conversion),
        growth = DashboardGrowth(
            views = growth.views,
            clicks = growth.clicks,
            favorites = growth.favorites,
            orders = growth.orders,
            revenue = growth.revenue
        ),
        series = series.map { p ->
            DashboardPoint(
                date = p.date,
                views = p.views,
                clicks = p.clicks,
                favorites = p.favorites,
                orders = p.orders,
                revenue = p.revenue
            )
        },
        topProducts = top_products.map { t ->
            DashboardTopProduct(
                productId = t.product_id,
                title = t.title,
                logoUri = t.logo_uri,
                views = t.views,
                clicks = t.clicks,
                favorites = t.favorites
            )
        }
    )
}
