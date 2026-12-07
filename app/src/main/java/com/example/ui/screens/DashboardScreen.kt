package com.example.ui.screens
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.database.ReelEntity
import com.example.domain.model.ai.DashboardOverview
import com.example.domain.model.ai.DashboardPoint
import com.example.domain.model.ai.DashboardTopProduct
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.DashboardViewModel
import com.example.ui.viewmodel.LiveAnalyticsViewModel
import com.example.ui.viewmodel.ProductViewModel
import com.example.ui.viewmodel.ReelViewModel
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.roundToInt
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.request.crossfade
// Colours are read straight from MaterialTheme / LocalAppColors so the
// dashboard follows light/dark mode like every other screen.

/**
 * The metrics the performance chart can show.
 *
 * The previous chart normalised four unrelated metrics (views, clicks,
 * favourites, revenue) independently and drew them on ONE shared, unlabelled
 * axis, which made any comparison between them meaningless. The chart now
 * plots a single metric at a time against a real, labelled y-axis.
 */
enum class ChartMetric(val labelAr: String, val unitAr: String) {
    VIEWS("المشاهدات", "مشاهدة"),
    CLICKS("النقرات", "نقرة"),
    FAVORITES("المفضلة", "مفضلة"),
    REVENUE("الإيراد", "درهم")
}
enum class TimePeriod(val labelAr: String, val days: Int, val apiPath: String) {
    DAILY("اليوم", 1, "day"),
    WEEKLY("الأسبوع", 7, "week"),
    MONTHLY("الشهر", 30, "month"),
    YEARLY("السنة", 365, "year")
}

/** One consistent section header for every dashboard card group. */
@Composable
private fun DashboardSectionTitle(title: String, icon: ImageVector? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = LocalAppColors.current.onBackground
        )
    }
}
@Composable
fun DashboardScreen(
    authViewModel: AuthViewModel = hiltViewModel(),
    dashboardViewModel: DashboardViewModel = hiltViewModel(),
    productViewModel: ProductViewModel = hiltViewModel(),
    reelViewModel: ReelViewModel = hiltViewModel(),
    liveAnalyticsViewModel: LiveAnalyticsViewModel = hiltViewModel(),
    modifier: Modifier = Modifier,
    onNavigateToContentManagement: () -> Unit = {},
    onNavigateToSubscription: () -> Unit = {}
) {
    val scrollState = rememberLazyListState()
    val dashboardState by dashboardViewModel.state.collectAsStateWithLifecycle()
    val dashboardOverview = dashboardState.overview
    val allProductsState by productViewModel.allProducts.collectAsStateWithLifecycle()
    val allReelsState by reelViewModel.reels.collectAsStateWithLifecycle()
    val currentUser by authViewModel.currentUser.collectAsStateWithLifecycle()
    val liveViews by liveAnalyticsViewModel.liveViews.collectAsStateWithLifecycle()
    val liveLikes by liveAnalyticsViewModel.liveLikes.collectAsStateWithLifecycle()
    val isConnected by liveAnalyticsViewModel.isConnected.collectAsStateWithLifecycle()
    // These ViewModels intentionally keep only a bounded recent cache.
    // Dashboard counters must use account/server totals rather than infer the
    // merchant's lifetime count from a capped UI snapshot.
    val merchantProductsCount = dashboardOverview?.totals?.products
        ?: currentUser?.productsCount
        ?: 0
    val allProducts = remember(allProductsState, currentUser) {
        allProductsState.filter { it.merchantId == currentUser?.id }
    }
    val allReels = remember(allReelsState, currentUser) {
        allReelsState.filter { it.merchantId == currentUser?.id }
    }
    // Fall back to THIS merchant's bounded cache, not every merchant's reels.
    val merchantReelsCount = currentUser?.reelsCount ?: allReels.size
    val totalViews = remember(allReels) { allReels.sumOf { it.viewsCount } }
    val totalLikes = remember(allReels) { allReels.sumOf { it.likesCount } }
    val totalProductsLikes = remember(allProducts) { allProducts.sumOf { it.likes } }
    val combinedLikes = totalLikes + totalProductsLikes
    var selectedPeriod by remember { mutableStateOf(TimePeriod.WEEKLY) }
    val chartData = remember(dashboardOverview) {
        buildChartData(dashboardOverview?.series ?: emptyList())
    }
    // Only claim "period" numbers when the overview actually has them; the
    // lifetime totals are labelled separately in the UI.
    val periodViews = dashboardOverview?.totals?.views
    val periodFavorites = dashboardOverview?.totals?.favorites
    Column(
        modifier = modifier.fillMaxSize().background(LocalAppColors.current.background)
    ) {
        val bannerCtx = androidx.compose.ui.platform.LocalContext.current
        // A one-shot connectivity CHECK cached in a remember is not a network
        // observation: the banner never appeared when the connection dropped
        // while the screen was open and never cleared when it came back. This
        // is the reactive pattern the rest of the app uses.
        val isOfflineNow by produceState(
            initialValue = !com.example.core.util.ConnectivityUtil.isOnline(bannerCtx)
        ) {
            val cm = bannerCtx.getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
                as android.net.ConnectivityManager
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { value = false }
                override fun onLost(network: android.net.Network) {
                    value = !com.example.core.util.ConnectivityUtil.isOnline(bannerCtx)
                }
            }
            try {
                cm.registerDefaultNetworkCallback(cb)
            } catch (_: Exception) {}
            awaitDispose {
                try { cm.unregisterNetworkCallback(cb) } catch (_: Exception) {}
            }
        }
        com.example.ui.components.OfflineBanner(
            isOffline = isOfflineNow,
            onRetry = { dashboardViewModel.refresh() }
        )
        if (dashboardState.isLoading && dashboardOverview == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        // The failed fetch used to leave the dashboard permanently empty: the
        // error was never rendered and there was no retry.
        if (dashboardState.error != null && dashboardOverview == null) {
            ErrorState(
                message = dashboardState.error ?: "",
                onRetry = { dashboardViewModel.refresh() }
            )
        }
        LazyColumn(
            state = scrollState,
            contentPadding = PaddingValues(bottom = 100.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item {
                DashboardHeader(
                    overview = dashboardOverview,
                    fallbackViews = totalViews,
                    productsCount = merchantProductsCount,
                    reelsCount = merchantReelsCount,
                    onRefresh = { dashboardViewModel.refresh() }
                )
            }
            item {
                LiveStatsSection(
                    liveViews = liveViews,
                    liveLikes = liveLikes,
                    isConnected = isConnected,
                    followersCount = currentUser?.followersCount ?: 0,
                    totalViews = totalViews,
                    periodViews = periodViews ?: 0L,
                    periodFavorites = periodFavorites ?: 0L
                )
            }
            // Every section is its own lazy item now. They used to be nested
            // inside ONE item, so the chart and both carousels were composed
            // eagerly even when they were far off screen.
            item {
                TimePeriodSelector(selectedPeriod = selectedPeriod, onPeriodChange = {
                    selectedPeriod = it
                    dashboardViewModel.onPeriodChanged(it.apiPath)
                })
            }
            item {
                SingleChartWithRatio(data = chartData)
            }
            item {
                OverviewSection(
                    productsCount = merchantProductsCount,
                    reelsCount = merchantReelsCount,
                    totalLikes = combinedLikes,
                    totalRevenue = dashboardOverview?.totals?.revenue ?: 0.0,
                    currency = dashboardOverview?.totals?.currency ?: (allProducts.firstOrNull()?.currency ?: "MAD")
                )
            }
            dashboardOverview?.let { ov ->
                item { PeriodInsightsSection(ov) }
                if (ov.topProducts.isNotEmpty()) {
                    item { TopProductsSection(ov.topProducts) }
                }
            }
            if (allReels.isNotEmpty()) {
                item {
                    TopPerformingReelsSection(
                        allReels.sortedByDescending { it.viewsCount + it.likesCount * 2 }.take(5)
                    )
                }
            }
        }
    }
}
data class DashboardChartData(
    val views: List<Double>,
    val clicks: List<Double>,
    val favorites: List<Double>,
    val revenue: List<Double>,
    val labels: List<String>
) {
    fun valuesFor(metric: ChartMetric): List<Double> = when (metric) {
        ChartMetric.VIEWS -> views
        ChartMetric.CLICKS -> clicks
        ChartMetric.FAVORITES -> favorites
        ChartMetric.REVENUE -> revenue
    }

    /** Rounds the maximum up to a readable axis bound (1, 2, 5 x 10^n). */
    fun axisMax(metric: ChartMetric): Double {
        val max = valuesFor(metric).maxOrNull() ?: 0.0
        if (max <= 0.0) return 1.0
        val exponent = Math.floor(Math.log10(max))
        val magnitude = Math.pow(10.0, exponent)
        val normalized = max / magnitude
        val step = when {
            normalized <= 1.0 -> 1.0
            normalized <= 2.0 -> 2.0
            normalized <= 5.0 -> 5.0
            else -> 10.0
        }
        return step * magnitude
    }
}

private fun buildChartData(series: List<DashboardPoint>): DashboardChartData {
    if (series.isEmpty()) {
        return DashboardChartData(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    }
    return DashboardChartData(
        views = series.map { it.views.toDouble() },
        clicks = series.map { it.clicks.toDouble() },
        favorites = series.map { it.favorites.toDouble() },
        revenue = series.map { it.revenue },
        labels = series.map { it.date }
    )
}
@Composable
private fun DashboardHeader(
    overview: DashboardOverview?,
    fallbackViews: Int,
    productsCount: Int,
    reelsCount: Int,
    onRefresh: () -> Unit
) {
    val totals = overview?.totals
    val growth = overview?.growth
    val viewsValue = totals?.views?.let { formatAnalyticsCount(it) } ?: "$fallbackViews"
    val clicksValue = totals?.let { formatAnalyticsCount(it.clicks) } ?: "—"
    val ordersValue = totals?.let { formatAnalyticsCount(it.orders) } ?: "—"
    val revenueValue = totals?.let { String.format(java.util.Locale.US, "%.0f %s", it.revenue, it.currency) } ?: "—"
    Column(
        modifier = Modifier.fillMaxWidth()
            .background(LocalAppColors.current.background)
            .padding(top = 20.dp, start = 16.dp, end = 16.dp, bottom = 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Column {
                Text(
                    "إحصائيات",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = LocalAppColors.current.onBackground
                )
                Text(
                    "بيانات حقيقية لحظة بلحظة",
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalAppColors.current.onSurfaceMuted
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "تحديث البيانات")
                }
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_statistik),
                            contentDescription = "إحصائيات",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        // Two cards per row. Four across left ~78 dp per card on a 360 dp
        // screen, which truncated both the title and the value.
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                MiniStatCard("المشاهدات", viewsValue, MaterialTheme.colorScheme.tertiary, Icons.Default.Visibility, Modifier.weight(1f), growth = growth?.views)
                MiniStatCard("النقرات", clicksValue, MaterialTheme.colorScheme.primary, Icons.Default.TouchApp, Modifier.weight(1f), growth = growth?.clicks)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                MiniStatCard("الطلبات", ordersValue, LocalAppColors.current.warning, Icons.Default.ShoppingCart, Modifier.weight(1f), growth = growth?.orders)
                MiniStatCard("الإيراد", revenueValue, LocalAppColors.current.success, Icons.Default.Payments, Modifier.weight(1f), growth = growth?.revenue)
            }
        }
        if (overview == null) {
            Spacer(Modifier.height(8.dp))
            Text("جاري تحميل بيانات الفترة…", style = MaterialTheme.typography.labelSmall, color = LocalAppColors.current.onSurfaceMuted)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "منتجاتك: $productsCount · ريلزك: $reelsCount",
            style = MaterialTheme.typography.labelSmall,
            color = LocalAppColors.current.onSurfaceMuted
        )
    }
}
@Composable
private fun MiniStatCard(
    title: String,
    value: String,
    color: Color,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    growth: Double? = null
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(AppRadius.md),
        color = LocalAppColors.current.surfaceVariant,
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
            Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = LocalAppColors.current.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(title, style = MaterialTheme.typography.labelSmall, color = LocalAppColors.current.onSurfaceMuted)
            if (growth != null) {
                val positive = growth >= 0.0
                Text(
                    text = (if (positive) "+" else "") + String.format(java.util.Locale.US, "%.1f%%", growth),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (positive) LocalAppColors.current.success else MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
@Composable
private fun LiveStatsSection(
    liveViews: Int,
    liveLikes: Int,
    isConnected: Boolean,
    followersCount: Int,
    totalViews: Int,
    periodViews: Long,
    periodFavorites: Long
) {
    // The pulse used to run forever, even while the WebSocket was down, and
    // it forced a recomposition of the section on every frame.
    val pulseAlpha = remember { Animatable(0.3f) }
    LaunchedEffect(isConnected) {
        if (!isConnected) {
            pulseAlpha.snapTo(0.3f)
            return@LaunchedEffect
        }
        while (true) {
            pulseAlpha.animateTo(1f, tween(1000))
            pulseAlpha.animateTo(0.3f, tween(1000))
        }
    }
    val dotColor = if (isConnected) LocalAppColors.current.success else MaterialTheme.colorScheme.error
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .graphicsLayer { alpha = pulseAlpha.value }
                    .background(dotColor, CircleShape)
            )
            Text(if (isConnected) "مباشر (WebSocket)" else "جاري الاتصال...", color = dotColor, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            LiveStatCard(title = "مشاهدات الآن", value = "$liveViews", icon = Icons.Rounded.Visibility, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.weight(1f))
            LiveStatCard(title = "إعجابات الآن", value = "$liveLikes", icon = Icons.Rounded.Favorite, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            LiveStatCard(title = "المتابعون", value = "$followersCount", icon = Icons.Rounded.Person, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            LiveStatCard(title = "مجموع المشاهدات", value = formatAnalyticsCount(totalViews.toLong()), icon = Icons.Rounded.BarChart, color = LocalAppColors.current.warning, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            LiveStatCard(title = "مشاهدات الفترة", value = formatAnalyticsCount(periodViews), icon = Icons.Rounded.Visibility, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.weight(1f))
            LiveStatCard(title = "مفضلة الفترة", value = formatAnalyticsCount(periodFavorites), icon = Icons.Rounded.Favorite, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        }
    }
}
@Composable
private fun LiveStatCard(title: String, value: String, icon: ImageVector, color: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(AppRadius.md),
        color = LocalAppColors.current.surfaceVariant,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(modifier = Modifier.size(36.dp).background(color.copy(alpha = 0.15f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
            }
            Column {
                Text(title, style = MaterialTheme.typography.labelSmall, color = LocalAppColors.current.onSurfaceMuted)
                Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = LocalAppColors.current.onBackground)
            }
        }
    }
}
@Composable
private fun TimePeriodSelector(selectedPeriod: TimePeriod, onPeriodChange: (TimePeriod) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(AppRadius.md))
            .background(LocalAppColors.current.surfaceVariant)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        TimePeriod.entries.forEach { period ->
            val isSelected = period == selectedPeriod
            Surface(
                onClick = { onPeriodChange(period) },
                modifier = Modifier.weight(1f).height(38.dp),
                shape = RoundedCornerShape(AppRadius.sm),
                color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        period.labelAr,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) Color.White else LocalAppColors.current.onSurfaceMuted
                    )
                }
            }
        }
    }
}
@Composable
private fun SingleChartWithRatio(
    data: DashboardChartData
) {
    var metric by remember { mutableStateOf(ChartMetric.VIEWS) }
    val values = data.valuesFor(metric)
    val axisMax = data.axisMax(metric)
    val total = remember(values) { values.sum() }
    val animProgress = remember { Animatable(0f) }
    LaunchedEffect(data, metric) {
        animProgress.snapTo(0f)
        animProgress.animateTo(1f, tween(700))
    }
    // The selected point is the "scrubber": the user can drag across the
    // chart to read the exact value of a bucket. It is the interaction that
    // makes the chart an analysis tool rather than a decoration.
    var selectedIndex by remember(data, metric) { mutableStateOf(-1) }
    val textMeasurer = rememberTextMeasurer()
    val axisColor = LocalAppColors.current.onSurfaceMuted
    val gridColor = LocalAppColors.current.border
    val metricColor = when (metric) {
        ChartMetric.VIEWS -> MaterialTheme.colorScheme.tertiary
        ChartMetric.CLICKS -> MaterialTheme.colorScheme.primary
        ChartMetric.FAVORITES -> MaterialTheme.colorScheme.error
        ChartMetric.REVENUE -> LocalAppColors.current.success
    }
    val currency = "MAD"

    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "أداء التفاعل",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = LocalAppColors.current.onBackground
            )
            Surface(
                shape = RoundedCornerShape(AppRadius.pill),
                color = metricColor.copy(alpha = 0.14f)
            ) {
                Text(
                    text = "الإجمالي: ${formatAxisValue(total, metric)} ${metric.unitAr}",
                    color = metricColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        MetricSwitcher(selected = metric, onSelect = { metric = it })
        Spacer(Modifier.height(12.dp))

        if (values.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
                    .clip(RoundedCornerShape(AppRadius.md))
                    .background(LocalAppColors.current.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "لا توجد بيانات لهذه الفترة",
                    color = LocalAppColors.current.onSurfaceMuted,
                    fontSize = 13.sp
                )
            }
        } else {
            val readout = if (selectedIndex in values.indices) {
                "${data.labels.getOrNull(selectedIndex).orEmpty()}  ·  " +
                    "${formatAxisValue(values[selectedIndex], metric)} ${metric.unitAr}"
            } else {
                "${values.size} نقطة · ${formatAxisValue(total, metric)} ${metric.unitAr}"
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(AppRadius.md))
                    .background(LocalAppColors.current.surfaceVariant)
                    .padding(start = 10.dp, end = 12.dp, top = 14.dp, bottom = 10.dp)
            ) {
                Text(
                    readout,
                    color = LocalAppColors.current.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .pointerInput(values.size, metric) {
                            detectTapGestures { offset ->
                                val count = values.size
                                if (count == 0) return@detectTapGestures
                                val step = size.width / (count - 1).coerceAtLeast(1)
                                val idx = (offset.x / step).roundToInt().coerceIn(0, count - 1)
                                selectedIndex = idx
                            }
                        }
                        .semantics {
                            contentDescription =
                                "رسم بياني لـ${metric.labelAr}: ${values.size} نقطة، الإجمالي ${formatAxisValue(total, metric)} ${metric.unitAr}"
                        }
                ) {
                    val w = size.width
                    val h = size.height
                    val labelWidth = 42.dp.toPx()
                    val plotWidth = (w - labelWidth).coerceAtLeast(1f)
                    val plotHeight = h
                    val stepX = if (values.size > 1) plotWidth / (values.size - 1) else 0f

                    // Horizontal grid lines + a labelled y-axis.
                    val gridSteps = 4
                    for (i in 0..gridSteps) {
                        val y = plotHeight - (i * (plotHeight / gridSteps))
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, y),
                            end = Offset(plotWidth, y),
                            strokeWidth = 1f
                        )
                        val axisValue = axisMax * i / gridSteps
                        val layout = textMeasurer.measure(
                            text = formatAxisValue(axisValue, metric),
                            style = TextStyle(fontSize = 10.sp, color = axisColor)
                        )
                        drawText(
                            textLayoutResult = layout,
                            topLeft = Offset(
                                x = plotWidth + 4.dp.toPx(),
                                y = (y - layout.size.height / 2f).coerceIn(0f, plotHeight - layout.size.height)
                            )
                        )
                    }

                    // X labels, drawn INSIDE the canvas bounds.
                    val labelEvery = (values.size / 4).coerceAtLeast(1)
                    data.labels.forEachIndexed { i, label ->
                        if (i % labelEvery == 0 || i == data.labels.lastIndex) {
                            val layout = textMeasurer.measure(
                                text = label,
                                style = TextStyle(fontSize = 10.sp, color = axisColor)
                            )
                            val x = (i * stepX - layout.size.width / 2f)
                                .coerceIn(0f, (plotWidth - layout.size.width).coerceAtLeast(0f))
                            drawText(
                                textLayoutResult = layout,
                                topLeft = Offset(x, plotHeight + 4.dp.toPx())
                            )
                        }
                    }

                    if (values.isEmpty() || stepX <= 0f) return@Canvas
                    val points = values.mapIndexed { i, v ->
                        val ratio = if (axisMax > 0) (v / axisMax).coerceIn(0.0, 1.0) else 0.0
                        Offset(
                            x = i * stepX,
                            y = plotHeight - (ratio * plotHeight * animProgress.value).toFloat()
                        )
                    }

                    // Filled area under the line for depth.
                    if (points.size > 1) {
                        val areaPath = Path().apply {
                            moveTo(points.first().x, plotHeight)
                            points.forEach { lineTo(it.x, it.y) }
                            lineTo(points.last().x, plotHeight)
                            close()
                        }
                        drawPath(
                            path = areaPath,
                            brush = Brush.verticalGradient(
                                colors = listOf(metricColor.copy(alpha = 0.28f), metricColor.copy(alpha = 0.02f)),
                                startY = 0f,
                                endY = plotHeight
                            )
                        )
                    }

                    val linePath = Path().apply {
                        moveTo(points[0].x, points[0].y)
                        for (i in 1 until points.size) {
                            val prev = points[i - 1]
                            val curr = points[i]
                            val cx = (prev.x + curr.x) / 2f
                            cubicTo(cx, prev.y, cx, curr.y, curr.x, curr.y)
                        }
                    }
                    drawPath(
                        path = linePath,
                        color = metricColor,
                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                    )
                    points.forEach { p ->
                        drawCircle(color = metricColor, radius = 3.dp.toPx(), center = p)
                        drawCircle(color = metricColor.copy(alpha = 0.25f), radius = 6.dp.toPx(), center = p)
                    }

                    // The scrubber marker.
                    if (selectedIndex in points.indices) {
                        val p = points[selectedIndex]
                        drawLine(
                            color = metricColor.copy(alpha = 0.5f),
                            start = Offset(p.x, 0f),
                            end = Offset(p.x, plotHeight),
                            strokeWidth = 1.5f
                        )
                        drawCircle(color = Color.White, radius = 5.dp.toPx(), center = p)
                        drawCircle(color = metricColor, radius = 3.5.dp.toPx(), center = p)
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricSwitcher(selected: ChartMetric, onSelect: (ChartMetric) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(AppRadius.md))
            .background(LocalAppColors.current.surfaceVariant)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        ChartMetric.entries.forEach { metric ->
            val isSelected = metric == selected
            Surface(
                onClick = { onSelect(metric) },
                modifier = Modifier.weight(1f).height(36.dp),
                shape = RoundedCornerShape(AppRadius.sm),
                color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        metric.labelAr,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) Color.White else LocalAppColors.current.onSurfaceMuted,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

private fun formatAxisValue(value: Double, metric: ChartMetric): String = when (metric) {
    ChartMetric.REVENUE -> String.format(java.util.Locale.US, "%.0f", value)
    else -> formatAnalyticsCount(value.toLong())
}

@Composable
private fun ChartLegendItem(title: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(modifier = Modifier.size(10.dp).background(color, CircleShape))
        Text(title, color = LocalAppColors.current.onSurfaceMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}
@Composable
private fun OverviewSection(productsCount: Int, reelsCount: Int, totalLikes: Int, totalRevenue: Double, currency: String) {
    Column(modifier = Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DashboardSectionTitle("نظرة عامة", Icons.Rounded.Insights)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OverviewCard("المنتجات", "$productsCount", MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
                OverviewCard("الريلز", "$reelsCount", MaterialTheme.colorScheme.primary, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OverviewCard("الإعجابات", "$totalLikes", MaterialTheme.colorScheme.error, Modifier.weight(1f))
                OverviewCard("الإيرادات", String.format(java.util.Locale.US, "%.0f %s", totalRevenue, currency), LocalAppColors.current.success, Modifier.weight(1f))
            }
        }
    }
}
@Composable
private fun OverviewCard(title: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.clip(RoundedCornerShape(10.dp)).background(LocalAppColors.current.surfaceVariant)
            .border(0.5.dp, LocalAppColors.current.border.copy(alpha = 0.7f), RoundedCornerShape(10.dp)).padding(10.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 10.sp, color = LocalAppColors.current.onSurfaceMuted)
            Text(value, fontSize = 16.sp, fontWeight = FontWeight.Black, color = LocalAppColors.current.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
@Composable
private fun PeriodInsightsSection(overview: DashboardOverview) {
    Column(modifier = Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DashboardSectionTitle("مؤشرات الفترة", Icons.Rounded.Analytics)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OverviewCard("معدل النقر", String.format(java.util.Locale.US, "%.1f%%", overview.rates.ctr * 100), MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
                OverviewCard("التحويل", String.format(java.util.Locale.US, "%.1f%%", overview.rates.conversion * 100), LocalAppColors.current.success, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OverviewCard("منتجات نشطة", "${overview.totals.activeProducts}", MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                OverviewCard("جديدة", "${overview.totals.newProducts}", LocalAppColors.current.warning, Modifier.weight(1f))
            }
        }
    }
}
@Composable
private fun TopProductsSection(products: List<DashboardTopProduct>) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        DashboardSectionTitle("أفضل المنتجات", Icons.Rounded.Inventory2)
        Spacer(Modifier.height(10.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // Compose throws "Key ... was already used" when two items share
            // a key, which kills the app. The server can send the same
            // product twice (or an empty product_id when a row cannot be
            // converted), so the list is de-duplicated before it is keyed.
            items(
                products.distinctBy { it.productId }.filter { it.productId.isNotBlank() },
                key = { it.productId }
            ) { product ->
                Column(
                    modifier = Modifier
                        .width(150.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(LocalAppColors.current.surfaceVariant)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (product.logoUri.isNotBlank()) {
                        coil3.compose.AsyncImage(
                            model = coil3.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                                .data(product.logoUri).crossfade(true).size(400, 400).build(),
                            contentDescription = product.title,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().height(80.dp).clip(RoundedCornerShape(8.dp))
                        )
                    }
                    Text(
                        product.title,
                        color = LocalAppColors.current.onBackground,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Icon(Icons.Rounded.Visibility, contentDescription = "مشاهدات", tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(12.dp))
                            Text(formatAnalyticsCount(product.views), color = LocalAppColors.current.onSurfaceMuted, fontSize = 11.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Icon(Icons.Rounded.TouchApp, contentDescription = "نقرات", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp))
                            Text(formatAnalyticsCount(product.clicks), color = LocalAppColors.current.onSurfaceMuted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}
/**
 * Formats a count for the analytics surfaces.
 *
 * The thresholds were wrong (>= 10_000 produced "k", so 999_999 was
 * rendered as "1000.0k") and the same value was formatted with different
 * suffixes on different screens. This helper is now the single source.
 */
private fun formatAnalyticsCount(value: Long): String = when {
    value >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", value / 1_000_000.0)
    value >= 1_000 -> String.format(java.util.Locale.US, "%.1fk", value / 1_000.0)
    else -> value.toString()
}
@Composable
private fun TopPerformingReelsSection(reels: List<ReelEntity>) {
    Column(modifier = Modifier.padding(vertical = 12.dp)) {
        DashboardSectionTitle("الريلزات البارزة", Icons.Rounded.Movie)
        Spacer(Modifier.height(10.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(reels, key = { it.id }) { reel ->
                Box(modifier = Modifier.width(130.dp).height(180.dp).clip(RoundedCornerShape(10.dp)).background(LocalAppColors.current.surfaceVariant)) {
                    if (reel.thumbnailUri.isNotBlank()) {
                        coil3.compose.AsyncImage(
                            model = coil3.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current).data(reel.thumbnailUri).crossfade(true).size(480, 480).build(),
                            placeholder = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder),
                            error = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder),
                            contentDescription = "صورة الريل المصغّرة", modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    }
                    Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, MaterialTheme.colorScheme.scrim.copy(alpha = 0.72f)))))
                    Column(modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)) {
                        Text(reel.description, color = Color.White, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Rounded.Visibility, contentDescription = "مشاهدات", tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(10.dp))
                            Text("${reel.viewsCount}", color = LocalAppColors.current.onSurfaceMuted, fontSize = 10.sp)
                            Icon(Icons.Rounded.Favorite, contentDescription = "إعجابات", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(10.dp))
                            Text("${reel.likesCount}", color = LocalAppColors.current.onSurfaceMuted, fontSize = 10.sp)
                        }
                    }
                }
            }
        }
    }
}
