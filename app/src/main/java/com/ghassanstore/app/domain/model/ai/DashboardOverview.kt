package com.ghassanstore.app.domain.model.ai
data class DashboardOverview(
    val period: String,
    val totals: DashboardTotals,
    val rates: DashboardRates,
    val growth: DashboardGrowth,
    val series: List<DashboardPoint>,
    val topProducts: List<DashboardTopProduct>
)
data class DashboardTotals(
    val views: Long = 0L,
    val clicks: Long = 0L,
    val favorites: Long = 0L,
    val orders: Long = 0L,
    val revenue: Double = 0.0,
    val currency: String = "MAD",
    val products: Int = 0,
    val activeProducts: Int = 0,
    val newProducts: Int = 0
)
data class DashboardRates(
    val ctr: Double = 0.0,
    val conversion: Double = 0.0
)
data class DashboardGrowth(
    val views: Double = 0.0,
    val clicks: Double = 0.0,
    val favorites: Double = 0.0,
    val orders: Double = 0.0,
    val revenue: Double = 0.0
)
data class DashboardPoint(
    val date: String = "",
    val views: Long = 0L,
    val clicks: Long = 0L,
    val favorites: Long = 0L,
    val orders: Long = 0L,
    val revenue: Double = 0.0
)
data class DashboardTopProduct(
    val productId: String,
    val title: String,
    val logoUri: String,
    val views: Long,
    val clicks: Long,
    val favorites: Long
)
