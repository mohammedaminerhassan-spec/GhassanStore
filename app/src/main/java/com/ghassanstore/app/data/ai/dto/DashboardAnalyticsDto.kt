package com.ghassanstore.app.data.ai.dto
import com.squareup.moshi.JsonClass
@JsonClass(generateAdapter = true)
data class DashboardOverviewDto(
    val period: String = "week",
    val generated_at: Long = 0L,
    val totals: DashboardTotalsDto = DashboardTotalsDto(),
    val rates: DashboardRatesDto = DashboardRatesDto(),
    val growth: DashboardGrowthDto = DashboardGrowthDto(),
    val series: List<DashboardPointDto> = emptyList(),
    val top_products: List<DashboardTopProductDto> = emptyList()
)
@JsonClass(generateAdapter = true)
data class DashboardTotalsDto(
    val views: Long = 0L,
    val clicks: Long = 0L,
    val favorites: Long = 0L,
    val orders: Long = 0L,
    val revenue: Double = 0.0,
    val currency: String = "MAD",
    val products: Int = 0,
    val active_products: Int = 0,
    val new_products: Int = 0
)
@JsonClass(generateAdapter = true)
data class DashboardRatesDto(
    val ctr: Double = 0.0,
    val conversion: Double = 0.0
)
@JsonClass(generateAdapter = true)
data class DashboardGrowthDto(
    val views: Double = 0.0,
    val clicks: Double = 0.0,
    val favorites: Double = 0.0,
    val orders: Double = 0.0,
    val revenue: Double = 0.0
)
@JsonClass(generateAdapter = true)
data class DashboardPointDto(
    val date: String = "",
    val views: Long = 0L,
    val clicks: Long = 0L,
    val favorites: Long = 0L,
    val orders: Long = 0L,
    val revenue: Double = 0.0
)
@JsonClass(generateAdapter = true)
data class DashboardTopProductDto(
    val product_id: String = "",
    val title: String = "",
    val logo_uri: String = "",
    val views: Long = 0L,
    val clicks: Long = 0L,
    val favorites: Long = 0L
)
