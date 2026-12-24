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
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
fun DashboardScreen(
    authViewModel: AuthViewModel = hiltViewModel(),
    dashboardViewModel: DashboardViewModel = hiltViewModel(),
    productViewModel: ProductViewModel = hiltViewModel(),
    reelViewModel: ReelViewModel = hiltViewModel(),
    liveAnalyticsViewModel: LiveAnalyticsViewModel = hiltViewModel(),
    modifier: Modifier = Modifier,
    onNavigateToContentManagement: () -> Unit = {},
    onOpenProduct: (String) -> Unit = {},
    onOpenReel: (String) -> Unit = {}
) {
    val scrollState = rememberSaveable(saver = androidx.compose.foundation.lazy.LazyListState.Saver) {
        androidx.compose.foundation.lazy.LazyListState()
    }
    val dashboardState by dashboardViewModel.state.collectAsStateWithLifecycle()
    val dashboardOverview = dashboardState.overview
    val currentUser by authViewModel.currentUser.collectAsStateWithLifecycle()
    val merchantProductsCount = dashboardOverview?.totals?.products
        ?: currentUser?.productsCount
        ?: 0
    val merchantReelsCount = currentUser?.reelsCount ?: 0
    var selectedPeriod by rememberSaveable {
        // Seed from the VM's persisted period so process-death restore can't
        // desync the selector highlight from the loaded data range.
        mutableStateOf(
            TimePeriod.entries.firstOrNull { it.apiPath == dashboardViewModel.currentPeriod }
                ?: TimePeriod.WEEKLY
        )
    }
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
            com.example.ui.components.ShimmerEffectHost {
                Column(
                    modifier = Modifier.fillMaxSize().padding(com.example.ui.components.AppSpacing.screen),
                    verticalArrangement = Arrangement.spacedBy(com.example.ui.components.AppSpacing.md)
                ) {
                    com.example.ui.components.ShimmerPlaceholder(
                        modifier = Modifier.fillMaxWidth().height(64.dp)
                    )
                    com.example.ui.components.ShimmerPlaceholder(
                        modifier = Modifier.fillMaxWidth().height(240.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(com.example.ui.components.AppSpacing.md)) {
                        com.example.ui.components.ShimmerPlaceholder(
                            modifier = Modifier.weight(1f).height(110.dp)
                        )
                        com.example.ui.components.ShimmerPlaceholder(
                            modifier = Modifier.weight(1f).height(110.dp)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(com.example.ui.components.AppSpacing.md)) {
                        com.example.ui.components.ShimmerPlaceholder(
                            modifier = Modifier.weight(1f).height(110.dp)
                        )
                        com.example.ui.components.ShimmerPlaceholder(
                            modifier = Modifier.weight(1f).height(110.dp)
                        )
                    }
                }
            }
        } else if (dashboardState.error != null && dashboardOverview == null) {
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
            dashboardState.error?.let { errorText ->
                item {
                    Surface(
                        shape = RoundedCornerShape(AppRadius.md),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f),
                        modifier = Modifier.padding(
                            horizontal = com.example.ui.components.AppSpacing.lg,
                            vertical = com.example.ui.components.AppSpacing.sm
                        )
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(
                                horizontal = com.example.ui.components.AppSpacing.md,
                                vertical = com.example.ui.components.AppSpacing.sm
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(com.example.ui.components.AppSpacing.sm)
                        ) {
                            Text(
                                text = errorText,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { dashboardViewModel.refresh() }) {
                                Text("إعادة المحاولة")
                            }
                        }
                    }
                }
            }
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
        modifier = modifier.border(
            1.dp,
            LocalAppColors.current.border,
            RoundedCornerShape(AppRadius.lg)
        ),
        shape = RoundedCornerShape(AppRadius.lg),
        color = LocalAppColors.current.surface,
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier.padding(com.example.ui.components.AppSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(com.example.ui.components.AppSpacing.xs)
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(color.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
            }
            Text(value, style = MaterialTheme.typography.titleLarge, color = LocalAppColors.current.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(title, style = MaterialTheme.typography.bodySmall, color = LocalAppColors.current.onSurfaceMuted, maxLines = 1)
            Surface(
                shape = RoundedCornerShape(AppRadius.pill),
                color = when {
                    growth != null && growth > 0 -> LocalAppColors.current.success.copy(alpha = 0.12f)
                    growth != null && growth < 0 -> MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
                    else -> LocalAppColors.current.surfaceVariant
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = com.example.ui.components.AppSpacing.sm, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (growth != null && growth != 0.0) {
                        Icon(
                            if (growth > 0) Icons.Rounded.TrendingUp else Icons.Rounded.TrendingDown,
                            contentDescription = null,
                            tint = if (growth > 0) LocalAppColors.current.success else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                    Text(
                        text = if (growth == null) "—" else (if (growth > 0) "+" else "") + String.format(java.util.Locale.US, "%.1f%%", growth),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = when {
                            growth == null -> LocalAppColors.current.onSurfaceMuted
                            growth > 0 -> LocalAppColors.current.success
                            growth < 0 -> MaterialTheme.colorScheme.error
                            else -> LocalAppColors.current.onSurfaceMuted
                        }
                    )
                }
            }
        }
    }
}
@Composable
private fun LiveStatusLine(liveAnalyticsViewModel: LiveAnalyticsViewModel = hiltViewModel()) {
    val liveViews by liveAnalyticsViewModel.liveViews.collectAsStateWithLifecycle()
    val liveLikes by liveAnalyticsViewModel.liveLikes.collectAsStateWithLifecycle()
    val isConnected by liveAnalyticsViewModel.isConnected.collectAsStateWithLifecycle()
    Surface(
        shape = RoundedCornerShape(AppRadius.pill),
        color = if (isConnected) LocalAppColors.current.success.copy(alpha = 0.12f)
            else LocalAppColors.current.surfaceVariant,
        modifier = Modifier.padding(
            horizontal = com.example.ui.components.AppSpacing.lg,
            vertical = com.example.ui.components.AppSpacing.sm
        )
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = com.example.ui.components.AppSpacing.md,
                vertical = com.example.ui.components.AppSpacing.sm
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(com.example.ui.components.AppSpacing.sm)
        ) {
            val pulseScale = if (isConnected) {
                val pulseTransition = androidx.compose.animation.core.rememberInfiniteTransition(label = "livePulse")
                pulseTransition.animateFloat(
                    initialValue = 0.85f,
                    targetValue = 1.15f,
                    animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                        animation = androidx.compose.animation.core.tween(900),
                        repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
                    ),
                    label = "livePulseScale"
                ).value
            } else {
                1f
            }
            Box(
                modifier = Modifier.size(8.dp)
                    .graphicsLayer {
                        scaleX = pulseScale
                        scaleY = pulseScale
                    }
                    .background(
                        if (isConnected) LocalAppColors.current.success
                        else LocalAppColors.current.onSurfaceMuted.copy(alpha = 0.5f),
                        CircleShape
                    )
            )
            Text(
                if (isConnected) "مباشر الآن · ${formatAnalyticsCount(liveViews.toLong())} مشاهدة · ${formatAnalyticsCount(liveLikes.toLong())} إعجاب"
                else "غير متصل — ستتحدث البيانات دوريًا",
                style = MaterialTheme.typography.labelMedium,
                color = LocalAppColors.current.onSurfaceMuted
            )
        }
    }
}
@Composable
private fun KpiRow(overview: DashboardOverview?) {
    val totals = overview?.totals
    val growth = overview?.growth
    Column(
        modifier = Modifier.padding(
            horizontal = com.example.ui.components.AppSpacing.lg,
            vertical = com.example.ui.components.AppSpacing.sm
        ),
        verticalArrangement = Arrangement.spacedBy(com.example.ui.components.AppSpacing.md)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(com.example.ui.components.AppSpacing.md), modifier = Modifier.fillMaxWidth()) {
            MiniStatCard("المشاهدات", totals?.views?.let { formatAnalyticsCount(it) } ?: "—", MaterialTheme.colorScheme.tertiary, Icons.Default.Visibility, Modifier.weight(1f), growth = growth?.views)
            MiniStatCard("النقرات", totals?.let { formatAnalyticsCount(it.clicks) } ?: "—", MaterialTheme.colorScheme.primary, Icons.Default.TouchApp, Modifier.weight(1f), growth = growth?.clicks)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(com.example.ui.components.AppSpacing.md), modifier = Modifier.fillMaxWidth()) {
            MiniStatCard("الطلبات", totals?.let { formatAnalyticsCount(it.orders) } ?: "—", LocalAppColors.current.warning, Icons.Default.ShoppingCart, Modifier.weight(1f), growth = growth?.orders)
            MiniStatCard("الإيراد", totals?.let { String.format(java.util.Locale.US, "%.0f %s", it.revenue, it.currency) } ?: "—", LocalAppColors.current.success, Icons.Default.Payments, Modifier.weight(1f), growth = growth?.revenue)
        }
    }
}
@Composable
private fun TimePeriodSelector(selectedPeriod: TimePeriod, onPeriodChange: (TimePeriod) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(AppRadius.pill))
            .background(LocalAppColors.current.surfaceVariant)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        TimePeriod.entries.forEach { period ->
            val isSelected = period == selectedPeriod
            Surface(
                onClick = { onPeriodChange(period) },
                modifier = Modifier.weight(1f).height(48.dp)
                    .semantics { set(androidx.compose.ui.semantics.SemanticsProperties.Selected, isSelected) },
                shape = RoundedCornerShape(AppRadius.pill),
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
    val animProgress = remember { Animatable(1f) }
    // Replay the grow animation only when the underlying data changes;
    // switching metrics must not collapse and regrow the chart.
    LaunchedEffect(data) {
        animProgress.snapTo(0f)
        animProgress.animateTo(
            1f,
            tween(600, easing = androidx.compose.animation.core.FastOutSlowInEasing)
        )
    }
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
    val animatedMetricColor by androidx.compose.animation.animateColorAsState(
        targetValue = metricColor,
        animationSpec = androidx.compose.animation.core.tween(
            300,
            easing = androidx.compose.animation.core.FastOutSlowInEasing
        ),
        label = "metricColor"
    )
    val density = androidx.compose.ui.platform.LocalDensity.current
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current ==
        androidx.compose.ui.unit.LayoutDirection.Rtl
    val axisLabelStyle = MaterialTheme.typography.labelSmall.copy(color = axisColor)
    val axisLayouts = remember(values, axisMax, metric, axisColor, density) {
        (0..4).map { i ->
            textMeasurer.measure(
                text = formatAxisValue(axisMax * i / 4, metric),
                style = axisLabelStyle
            )
        }
    }
    val xLabelLayouts = remember(displayLabels, axisColor, density) {
        displayLabels.map { label ->
            textMeasurer.measure(text = label, style = axisLabelStyle)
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
                color = animatedMetricColor.copy(alpha = 0.14f)
            ) {
                Text(
                    text = "الإجمالي: ${formatAxisValue(total, metric)} ${metric.unitAr}",
                    color = animatedMetricColor,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = com.example.ui.components.AppSpacing.md, vertical = 5.dp)
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        MetricSwitcher(selected = metric, onSelect = { metric = it })
        Spacer(Modifier.height(12.dp))

        if (values.isEmpty() || values.all { it == 0.0 }) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 200.dp)
                    .clip(RoundedCornerShape(AppRadius.lg))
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
                    .clip(RoundedCornerShape(AppRadius.lg))
                    .background(LocalAppColors.current.surface)
                    .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(AppRadius.lg))
                    .padding(
                        start = com.example.ui.components.AppSpacing.sm,
                        end = com.example.ui.components.AppSpacing.md,
                        top = com.example.ui.components.AppSpacing.md,
                        bottom = com.example.ui.components.AppSpacing.sm
                    )
            ) {
                Surface(
                    shape = RoundedCornerShape(AppRadius.pill),
                    color = animatedMetricColor.copy(alpha = 0.12f),
                    modifier = Modifier.padding(bottom = com.example.ui.components.AppSpacing.xs)
                ) {
                    Text(
                        readout,
                        color = LocalAppColors.current.onSurface,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(
                            horizontal = com.example.ui.components.AppSpacing.md,
                            vertical = com.example.ui.components.AppSpacing.xs
                        )
                    )
                }
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(208.dp)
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
                            detectTapGestures { offset ->
                                val idx = indexForX(offset.x)
                                if (idx >= 0) selectedIndex = idx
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
                    val plotLeft = if (isRtl) labelWidth else 0f
                    fun baseX(x: Float): Float = if (isRtl) plotLeft + (plotWidth - x) else x
                    val plotHeight = (h - 20.dp.toPx()).coerceAtLeast(1f)
                    val stepX = if (displayValues.size > 1) plotWidth / (displayValues.size - 1) else 0f
                    val gridSteps = 4
                    val dashEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                        intervals = floatArrayOf(4.dp.toPx(), 4.dp.toPx()),
                        phase = 0f
                    )
                    for (i in 0..gridSteps) {
                        val y = plotHeight - (i * (plotHeight / gridSteps))
                        drawLine(
                            color = if (i == 0) gridColor else gridColor.copy(alpha = 0.55f),
                            start = Offset(baseX(0f), y),
                            end = Offset(baseX(plotWidth), y),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = if (i == 0) null else dashEffect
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
                    val labelIndices = setOf(
                        0,
                        displayLabels.size / 4,
                        displayLabels.size / 2,
                        (displayLabels.size * 3) / 4,
                        displayLabels.lastIndex,
                    )
                    displayLabels.forEachIndexed { i, _ ->
                        if (i in labelIndices) {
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
                                colors = listOf(animatedMetricColor.copy(alpha = 0.20f), animatedMetricColor.copy(alpha = 0.0f)),
                                startY = 0f,
                                endY = plotHeight
                            )
                        )
                    }

                    // Catmull-Rom smoothing: the curve passes through points with
                    // natural slopes (midpoint-cubic flattened every point into a shelf).
                    val linePath = Path().apply {
                        moveTo(points[0].x, points[0].y)
                        for (i in 1 until points.size) {
                            val p0 = points.getOrElse(i - 2) { points[i - 1] }
                            val p1 = points[i - 1]
                            val p2 = points[i]
                            val p3 = points.getOrElse(i + 1) { p2 }
                            val c1x = p1.x + (p2.x - p0.x) / 6f
                            val c1y = p1.y + (p2.y - p0.y) / 6f
                            val c2x = p2.x - (p3.x - p1.x) / 6f
                            val c2y = p2.y - (p3.y - p1.y) / 6f
                            cubicTo(c1x, c1y, c2x, c2y, p2.x, p2.y)
                        }
                    }
                    drawPath(
                        path = linePath,
                        color = animatedMetricColor,
                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                    )
                    // No per-point dots (beaded-necklace look); emphasize only the latest point.
                    points.lastOrNull()?.let { p ->
                        drawCircle(color = animatedMetricColor.copy(alpha = 0.18f), radius = 7.dp.toPx(), center = p)
                        drawCircle(color = animatedMetricColor, radius = 3.5.dp.toPx(), center = p)
                    }
                    if (selectedIndex in points.indices) {
                        val p = points[selectedIndex]
                        drawLine(
                            color = animatedMetricColor.copy(alpha = 0.5f),
                            start = Offset(p.x, 0f),
                            end = Offset(p.x, plotHeight),
                            strokeWidth = 1.5f
                        )
                        drawCircle(color = Color.White, radius = 5.dp.toPx(), center = p)
                        drawCircle(color = animatedMetricColor, radius = 3.5.dp.toPx(), center = p)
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
            .clip(RoundedCornerShape(AppRadius.pill))
            .background(LocalAppColors.current.surfaceVariant)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        ChartMetric.entries.forEach { metric ->
            val isSelected = metric == selected
            Surface(
                onClick = { onSelect(metric) },
                modifier = Modifier.weight(1f).height(48.dp)
                    .semantics { set(androidx.compose.ui.semantics.SemanticsProperties.Selected, isSelected) },
                shape = RoundedCornerShape(AppRadius.pill),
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
            items(
                products.distinctBy { it.productId }.filter { it.productId.isNotBlank() },
                key = { it.productId }
            ) { product ->
                Column(
                    modifier = Modifier
                        .width(150.dp)
                        .clip(RoundedCornerShape(AppRadius.md))
                        .background(LocalAppColors.current.surface)
                        .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(AppRadius.md))
                        .clickable { onProductClick(product.productId) }
                        .padding(com.example.ui.components.AppSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(com.example.ui.components.AppSpacing.sm)
                ) {
                    if (product.logoUri.isNotBlank()) {
                        coil3.compose.AsyncImage(
                            model = coil3.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                                .data(product.logoUri).crossfade(true).size(400, 400).build(),
                            placeholder = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder),
                            error = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder),
                            contentDescription = product.title,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().height(80.dp).clip(RoundedCornerShape(AppRadius.sm))
                        )
                    }
                    Text(
                        product.title,
                        color = LocalAppColors.current.onBackground,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Icon(Icons.Rounded.Visibility, contentDescription = "مشاهدات", tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(12.dp))
                            Text(formatAnalyticsCount(product.views), style = MaterialTheme.typography.labelSmall, color = LocalAppColors.current.onSurfaceMuted)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Icon(Icons.Rounded.TouchApp, contentDescription = "نقرات", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp))
                            Text(formatAnalyticsCount(product.clicks), style = MaterialTheme.typography.labelSmall, color = LocalAppColors.current.onSurfaceMuted)
                        }
                    }
                }
            }
        }
    }
}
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
    val allReelsState by reelViewModel.reels.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        if (allReelsState.isEmpty()) reelViewModel.loadReels()
    }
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
                Box(modifier = Modifier.width(130.dp).height(180.dp).clip(RoundedCornerShape(AppRadius.md)).background(LocalAppColors.current.surfaceVariant).clickable { onReelClick(reel.id) }) {
                    if (reel.thumbnailUri.isNotBlank()) {
                        coil3.compose.AsyncImage(
                            model = coil3.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current).data(reel.thumbnailUri).crossfade(true).size(480, 480).build(),
                            placeholder = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder),
                            error = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder),
                            contentDescription = "صورة الريل المصغّرة", modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    }
                    Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, MaterialTheme.colorScheme.scrim.copy(alpha = 0.72f)))))
                    Column(modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)) {
                        Text(reel.description, color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Rounded.Visibility, contentDescription = "مشاهدات", tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(12.dp))
                            Text(formatAnalyticsCount(reel.viewsCount.toLong()), color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelSmall)
                            Icon(Icons.Rounded.Favorite, contentDescription = "إعجابات", tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(12.dp))
                            Text(formatAnalyticsCount(reel.likesCount.toLong()), color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}
