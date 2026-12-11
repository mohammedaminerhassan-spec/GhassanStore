package com.example.data.ai.repository
import com.example.core.domain.AppError
import com.example.core.domain.Result
import com.example.data.ai.dto.DashboardOverviewDto
import com.example.data.ai.remote.AiApiService
import com.example.domain.model.ai.DashboardGrowth
import com.example.domain.model.ai.DashboardOverview
import com.example.domain.model.ai.DashboardPoint
import com.example.domain.model.ai.DashboardRates
import com.example.domain.model.ai.DashboardTopProduct
import com.example.domain.model.ai.DashboardTotals
import com.example.domain.repository.ai.IDashboardAnalyticsRepository
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
class DashboardAnalyticsRepositoryImpl @Inject constructor(
    private val aiApiService: AiApiService
) : IDashboardAnalyticsRepository {
    override suspend fun getOverview(period: String): Result<DashboardOverview> {
        // Converted to core Result to match IDashboardAnalyticsRepository
        // (F). HTTP code preserved via AppError.Network.ServerError (the
        // same mapping RepositoryImpls uses); empty 200 body is Unknown.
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
