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
import androidx.compose.ui.semantics.selected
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
import androidx.compose.runtime.saveable.rememberSaveable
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
    onNavigateToSubscription: () -> Unit = {},
    onOpenProduct: (String) -> Unit = {},
    onOpenReel: (String) -> Unit = {}
) {
    val scrollState = rememberSaveable(saver = androidx.compose.foundation.lazy.LazyListState.Saver) {
        androidx.compose.foundation.lazy.LazyListState()
    }
    val dashboardState by dashboardViewModel.state.collectAsStateWithLifecycle()
    val dashboardOverview = dashboardState.overview
    // No top-reels field exists in DashboardOverview or
    // DashboardAnalyticsDto (verified: only topProducts) — BLOCKED on a
    // backend overview field. Until then the reels cache collect lives
    // inside TopReelsSection only (composed when that lazy item shows),
    // not at this root. Product/live flows likewise aren't collected here:
    // counts come from overview/user server totals.
    val currentUser by authViewModel.currentUser.collectAsStateWithLifecycle()
    val merchantProductsCount = dashboardOverview?.totals?.products
        ?: currentUser?.productsCount
        ?: 0
    val merchantReelsCount = currentUser?.reelsCount ?: 0
    var selectedPeriod by rememberSaveable { mutableStateOf(TimePeriod.WEEKLY) }
    val chartData = remember(dashboardOverview) {
        buildChartData(dashboardOverview?.series ?: emptyList())
    }
    Column(
        modifier = modifier.fillMaxSize().background(LocalAppColors.current.background)
    ) {
        val isOfflineNow by com.example.ui.components.rememberIsOffline()
        com.example.ui.components.OfflineBanner(
            isOffline = isOfflineNow,
            onRetry = { dashboardViewModel.refresh() }
        )
        if (dashboardState.isLoading && dashboardOverview == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                repeat(4) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(110.dp)
                            .clip(RoundedCornerShape(AppRadius.md))
                            .background(LocalAppColors.current.surfaceVariant.copy(alpha = 0.6f))
                    )
                }
            }
        } else if (dashboardState.error != null && dashboardOverview == null) {
            // The failed fetch used to leave the dashboard permanently empty: the
            // error was never rendered and there was no retry. Now error is a
            // branch of its own — content (chart/KPIs) is not stacked under it.
            ErrorState(
                message = dashboardState.error ?: "",
                onRetry = { dashboardViewModel.refresh() },
                modifier = Modifier.fillMaxSize()
            )
        } else {
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(
            isRefreshing = dashboardState.isLoading,
            onRefresh = { dashboardViewModel.refresh() },
            modifier = Modifier.fillMaxSize()
        ) {
        LazyColumn(
            state = scrollState,
            contentPadding = PaddingValues(bottom = 100.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item {
                DashboardHeader(
                    overview = dashboardOverview,
                    productsCount = merchantProductsCount,
                    reelsCount = merchantReelsCount,
                    onRefresh = { dashboardViewModel.refresh() }
                )
            }
            item {
                LiveStatusLine(liveAnalyticsViewModel)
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
                SingleChartWithRatio(
                    data = chartData,
                    onNavigateToContentManagement = onNavigateToContentManagement
                )
            }
            item {
                KpiRow(overview = dashboardOverview)
            }
            dashboardOverview?.let { ov ->
                if (ov.topProducts.isNotEmpty()) {
                    item { TopProductsSection(ov.topProducts, onOpenProduct) }
                }
            }
            item {
                TopReelsSection(
                    reelViewModel = reelViewModel,
                    merchantId = currentUser?.id,
                    onOpenReel = onOpenReel
                )
            }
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

private fun bucketizeForChart(values: List<Double>, maxPoints: Int): List<Double> {
    if (values.size <= maxPoints) return values
    val bucketSize = (values.size + maxPoints - 1) / maxPoints
    return values.chunked(bucketSize) { chunk -> chunk.average() }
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
    productsCount: Int,
    reelsCount: Int,
    onRefresh: () -> Unit
) {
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
            IconButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = "تحديث البيانات")
            }
        }
        if (overview == null) {
            Spacer(Modifier.height(8.dp))
            Text("جاري تحميل بيانات الفترة…", style = MaterialTheme.typography.labelSmall, color = LocalAppColors.current.onSurfaceMuted)
        }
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
            if (growth != null && growth != 0.0) {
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
private fun LiveStatusLine(liveAnalyticsViewModel: LiveAnalyticsViewModel = hiltViewModel()) {
    // Scoped collect: live ticks recompose only this line, not the dashboard.
    val liveViews by liveAnalyticsViewModel.liveViews.collectAsStateWithLifecycle()
    val liveLikes by liveAnalyticsViewModel.liveLikes.collectAsStateWithLifecycle()
    val isConnected by liveAnalyticsViewModel.isConnected.collectAsStateWithLifecycle()
    Row(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier.size(8.dp)
                .background(
                    if (isConnected) LocalAppColors.current.success
                    else LocalAppColors.current.onSurfaceMuted.copy(alpha = 0.5f),
                    CircleShape
                )
        )
        Text(
            if (isConnected) "مباشر الآن · $liveViews مشاهدة · $liveLikes إعجاب"
            else "غير متصل — ستتحدث البيانات دوريًا",
            style = MaterialTheme.typography.labelSmall,
            color = LocalAppColors.current.onSurfaceMuted
        )
    }
}

/** The only KPI cards on the dashboard: period totals with deltas. */
@Composable
private fun KpiRow(overview: DashboardOverview?) {
    val totals = overview?.totals
    val growth = overview?.growth
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            MiniStatCard("المشاهدات", totals?.views?.let { formatAnalyticsCount(it) } ?: "—", MaterialTheme.colorScheme.tertiary, Icons.Default.Visibility, Modifier.weight(1f), growth = growth?.views)
            MiniStatCard("النقرات", totals?.let { formatAnalyticsCount(it.clicks) } ?: "—", MaterialTheme.colorScheme.primary, Icons.Default.TouchApp, Modifier.weight(1f), growth = growth?.clicks)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            MiniStatCard("الطلبات", totals?.let { formatAnalyticsCount(it.orders) } ?: "—", LocalAppColors.current.warning, Icons.Default.ShoppingCart, Modifier.weight(1f), growth = growth?.orders)
            MiniStatCard("الإيراد", totals?.let { String.format(java.util.Locale.US, "%.0f %s", it.revenue, it.currency) } ?: "—", LocalAppColors.current.success, Icons.Default.Payments, Modifier.weight(1f), growth = growth?.revenue)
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
                modifier = Modifier.weight(1f).height(48.dp)
                    .semantics { selected = isSelected },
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
    data: DashboardChartData,
    onNavigateToContentManagement: () -> Unit = {}
) {
    var metric by remember { mutableStateOf(ChartMetric.VIEWS) }
    val values = data.valuesFor(metric)
    // Bucket long series (e.g. YEARLY=365) to ≤60 drawn points: drawing two
    // circles per point per animation frame janked low-end devices.
    val displayValues = remember(values) { bucketizeForChart(values, 60) }
    val displayLabels = remember(data.labels, displayValues.size) {
        if (data.labels.size == displayValues.size) {
            data.labels
        } else {
            List(displayValues.size) { i ->
                val srcIdx = if (displayValues.isEmpty()) 0
                else (i * data.labels.size / displayValues.size).coerceAtMost(data.labels.lastIndex.coerceAtLeast(0))
                data.labels.getOrNull(srcIdx).orEmpty()
            }
        }
    }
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
    var selectedIndex by remember(data, metric, displayValues.size) { mutableStateOf(-1) }
    val textMeasurer = rememberTextMeasurer()
    val axisColor = LocalAppColors.current.onSurfaceMuted
    val gridColor = LocalAppColors.current.border
    val metricColor = when (metric) {
        ChartMetric.VIEWS -> MaterialTheme.colorScheme.tertiary
        ChartMetric.CLICKS -> MaterialTheme.colorScheme.primary
        ChartMetric.FAVORITES -> MaterialTheme.colorScheme.error
        ChartMetric.REVENUE -> LocalAppColors.current.success
    }
    // Cache text layouts: measuring inside Canvas.draw re-ran on every
    // frame of the 700ms entrance animation.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current ==
        androidx.compose.ui.unit.LayoutDirection.Rtl
    val axisLayouts = remember(values, axisMax, metric, axisColor, density) {
        (0..4).map { i ->
            textMeasurer.measure(
                text = formatAxisValue(axisMax * i / 4, metric),
                style = TextStyle(fontSize = 10.sp, color = axisColor)
            )
        }
    }
    val xLabelLayouts = remember(displayLabels, axisColor, density) {
        displayLabels.map { label ->
            textMeasurer.measure(text = label, style = TextStyle(fontSize = 10.sp, color = axisColor))
        }
    }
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

        if (values.isEmpty() || values.all { it == 0.0 }) {
            // Zero-data is an empty state, not a flatline chart: never draw a
            // fake axis/grid for a merchant with no activity yet.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 200.dp)
                    .clip(RoundedCornerShape(AppRadius.md))
                    .background(LocalAppColors.current.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp)
                ) {
                    Icon(
                        Icons.Rounded.BarChart,
                        contentDescription = null,
                        tint = LocalAppColors.current.onSurfaceMuted,
                        modifier = Modifier.size(36.dp)
                    )
                    Text(
                        "لا بيانات بعد",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = LocalAppColors.current.onBackground
                    )
                    Text(
                        "انشر أول منتج أو ريلز وستظهر إحصائياته هنا",
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalAppColors.current.onSurfaceMuted,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = onNavigateToContentManagement,
                        modifier = Modifier.height(48.dp)
                    ) { Text("الذهاب إلى إدارة المحتوى") }
                }
            }
        } else {
            val readout = if (selectedIndex in displayValues.indices) {
                "${displayLabels.getOrNull(selectedIndex).orEmpty()}  ·  " +
                    "${formatAxisValue(displayValues[selectedIndex], metric)} ${metric.unitAr}"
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
                        .pointerInput(displayValues.size, metric, isRtl) {
                            // Same geometry as the draw block: 42dp y-axis
                            // reserve + RTL mirroring. The old mapping used
                            // the full canvas width, so taps drifted from the
                            // drawn points toward the far edge.
                            fun indexForX(x: Float): Int {
                                val count = displayValues.size
                                if (count == 0) return -1
                                val labelWidthPx = 42.dp.toPx()
                                val plotWidth = (size.width - labelWidthPx).coerceAtLeast(1f)
                                val step = plotWidth / (count - 1).coerceAtLeast(1)
                                val plotX = if (isRtl) labelWidthPx + plotWidth - x else x
                                return (plotX / step).roundToInt().coerceIn(0, count - 1)
                            }
                            detectTapGestures { offset ->
                                val idx = indexForX(offset.x)
                                if (idx >= 0) selectedIndex = idx
                            }
                        }
                        .pointerInput(displayValues.size, metric, isRtl) {
                            fun indexForX(x: Float): Int {
                                val count = displayValues.size
                                if (count == 0) return -1
                                val labelWidthPx = 42.dp.toPx()
                                val plotWidth = (size.width - labelWidthPx).coerceAtLeast(1f)
                                val step = plotWidth / (count - 1).coerceAtLeast(1)
                                val plotX = if (isRtl) labelWidthPx + plotWidth - x else x
                                return (plotX / step).roundToInt().coerceIn(0, count - 1)
                            }
                            androidx.compose.foundation.gestures.detectDragGestures(
                                onDragStart = { change ->
                                    val idx = indexForX(change.position.x)
                                    if (idx >= 0) selectedIndex = idx
                                    change.consume()
                                },
                                onDrag = { change, _ ->
                                    val idx = indexForX(change.position.x)
                                    if (idx >= 0) selectedIndex = idx
                                    change.consume()
                                }
                            )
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
                    // RTL: time axis mirrored, y-axis labels reserved on the left.
                    val plotLeft = if (isRtl) labelWidth else 0f
                    fun baseX(x: Float): Float = if (isRtl) plotLeft + (plotWidth - x) else x
                    // Reserve bottom room for x labels so they render INSIDE
                    // the canvas instead of clipping at its edge.
                    val plotHeight = (h - 20.dp.toPx()).coerceAtLeast(1f)
                    val stepX = if (displayValues.size > 1) plotWidth / (displayValues.size - 1) else 0f

                    // Horizontal grid lines + a labelled y-axis.
                    val gridSteps = 4
                    for (i in 0..gridSteps) {
                        val y = plotHeight - (i * (plotHeight / gridSteps))
                        drawLine(
                            color = gridColor,
                            start = Offset(baseX(0f), y),
                            end = Offset(baseX(plotWidth), y),
                            strokeWidth = 1f
                        )
                        val layout = axisLayouts.getOrNull(i) ?: continue
                        drawText(
                            textLayoutResult = layout,
                            topLeft = Offset(
                                x = if (isRtl) 4.dp.toPx() else plotWidth + 4.dp.toPx(),
                                y = (y - layout.size.height / 2f).coerceIn(0f, plotHeight - layout.size.height)
                            )
                        )
                    }

                    // X labels, drawn INSIDE the canvas bounds.
                    val labelEvery = (displayValues.size / 4).coerceAtLeast(1)
                    displayLabels.forEachIndexed { i, _ ->
                        if (i % labelEvery == 0 || i == displayLabels.lastIndex) {
                            val layout = xLabelLayouts.getOrNull(i) ?: return@forEachIndexed
                            val centerX = baseX(i * stepX)
                            val x = (centerX - layout.size.width / 2f)
                                .coerceIn(0f, (w - layout.size.width).coerceAtLeast(0f))
                            drawText(
                                textLayoutResult = layout,
                                topLeft = Offset(x, plotHeight + 4.dp.toPx())
                            )
                        }
                    }

                    if (displayValues.isEmpty() || stepX <= 0f) return@Canvas
                    val points = displayValues.mapIndexed { i, v ->
                        val ratio = if (axisMax > 0) (v / axisMax).coerceIn(0.0, 1.0) else 0.0
                        Offset(
                            x = baseX(i * stepX),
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
                modifier = Modifier.weight(1f).height(48.dp)
                    .semantics { selected = isSelected },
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
private fun TopProductsSection(products: List<DashboardTopProduct>, onProductClick: (String) -> Unit = {}) {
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
                        .clickable { onProductClick(product.productId) }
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
private fun TopReelsSection(
    reelViewModel: ReelViewModel,
    merchantId: String?,
    onOpenReel: (String) -> Unit
) {
    // Scoped collect: only this section subscribes to the reels cache.
    val allReelsState by reelViewModel.reels.collectAsStateWithLifecycle()
    val topReels = remember(allReelsState, merchantId) {
        allReelsState
            .filter { it.merchantId == merchantId }
            .sortedByDescending { it.viewsCount + it.likesCount * 2 }
            .take(5)
    }
    if (topReels.isNotEmpty()) {
        TopPerformingReelsSection(topReels, onOpenReel)
    }
}
@Composable
private fun TopPerformingReelsSection(reels: List<ReelEntity>, onReelClick: (String) -> Unit = {}) {
    Column(modifier = Modifier.padding(vertical = 12.dp)) {
        DashboardSectionTitle("الريلزات البارزة", Icons.Rounded.Movie)
        Spacer(Modifier.height(10.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(reels, key = { it.id }) { reel ->
                Box(modifier = Modifier.width(130.dp).height(180.dp).clip(RoundedCornerShape(10.dp)).background(LocalAppColors.current.surfaceVariant).clickable { onReelClick(reel.id) }) {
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
