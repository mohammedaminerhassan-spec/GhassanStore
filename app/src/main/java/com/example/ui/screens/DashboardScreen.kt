package com.example.ui.screens

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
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
import androidx.hilt.navigation.compose.hiltViewModel
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.blur

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.request.crossfade
private val Purple1 = Color(0xFF7C3AED)
private val Purple2 = Color(0xFF6366F1)
private val Green1 = Color(0xFF10B981)
private val Blue1 = Color(0xFF3B82F6)
private val Orange1 = Color(0xFFF59E0B)
private val Red1 = Color(0xFFEF4444)
private val Cyan1 = Color(0xFF06B6D4)
private val Pink1 = Color(0xFFEC4899)

enum class TimePeriod(val labelAr: String, val days: Int, val apiPath: String) {
    DAILY("اليوم", 1, "day"),
    WEEKLY("الأسبوع", 7, "week"),
    MONTHLY("الشهر", 30, "month"),
    YEARLY("السنة", 365, "year")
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

    val allProducts = remember(allProductsState, currentUser) {
        allProductsState.filter { it.merchantId == currentUser?.id }
    }
    val allReels = remember(allReelsState, currentUser) {
        allReelsState.filter { it.merchantId == currentUser?.id }
    }

    val totalViews = remember(allReels) { allReels.sumOf { it.viewsCount } }
    val totalLikes = remember(allReels) { allReels.sumOf { it.likesCount } }
    val totalProductsLikes = remember(allProducts) { allProducts.sumOf { it.likes } }
    val combinedLikes = totalLikes + totalProductsLikes

    var selectedPeriod by remember { mutableStateOf(TimePeriod.WEEKLY) }

    val chartData = remember(dashboardOverview) {
        buildChartData(dashboardOverview?.series ?: emptyList())
    }

    val donutViews = dashboardOverview?.totals?.views ?: totalViews.toLong()
    val donutLikes = dashboardOverview?.totals?.favorites ?: combinedLikes.toLong()

    Column(
        modifier = modifier.fillMaxSize().background(LocalAppColors.current.background)
    ) {

        val bannerCtx = androidx.compose.ui.platform.LocalContext.current
        var offlineTick by remember { mutableStateOf(0) }
        val isOfflineNow = remember(offlineTick) {
            !com.example.core.util.ConnectivityUtil.isOnline(bannerCtx)
        }
        com.example.ui.components.OfflineBanner(isOffline = isOfflineNow, onRetry = { offlineTick++ })

        if (dashboardState.isLoading && dashboardOverview == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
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
                    productsCount = allProducts.size,
                    reelsCount = allReels.size
                )
            }

            item { LiveStatsSection(liveViews, liveLikes, isConnected, currentUser?.followersCount ?: 0, totalViews) }

            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {

                    TimePeriodSelector(selectedPeriod = selectedPeriod, onPeriodChange = {
                        selectedPeriod = it
                        dashboardViewModel.onPeriodChanged(it.apiPath)
                    })
                    SingleChartWithRatio(data = chartData, period = selectedPeriod, totalViews = donutViews, totalLikes = donutLikes)
                    OverviewSection(
                        productsCount = allProducts.size,
                        reelsCount = allReels.size,
                        totalLikes = combinedLikes,
                        totalRevenue = dashboardOverview?.totals?.revenue ?: 0.0,
                        currency = dashboardOverview?.totals?.currency ?: (allProducts.firstOrNull()?.currency ?: "MAD")
                    )
                    dashboardOverview?.let { ov ->
                        PeriodInsightsSection(ov)
                        if (ov.topProducts.isNotEmpty()) {
                            TopProductsSection(ov.topProducts)
                        }
                    }
                    if (allReels.isNotEmpty()) {
                        TopPerformingReelsSection(allReels.sortedByDescending { it.viewsCount + it.likesCount * 2 }.take(5))
                    }
                }
            }
        }
    }
}

data class DashboardChartData(
    val views: List<Float>,
    val clicks: List<Float>,
    val favorites: List<Float>,
    val revenue: List<Float>,
    val labels: List<String>
)

private fun buildChartData(series: List<DashboardPoint>): DashboardChartData {
    if (series.isEmpty()) {
        return DashboardChartData(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    }
    fun norm(values: List<Long>): List<Float> {
        val max = values.maxOrNull() ?: 0L
        return if (max <= 0L) values.map { 0f } else values.map { it.toFloat() / max }
    }
    fun normDouble(values: List<Double>): List<Float> {
        val max = values.maxOrNull() ?: 0.0
        return if (max <= 0.0) values.map { 0f } else values.map { (it / max).toFloat() }
    }
    return DashboardChartData(
        views = norm(series.map { it.views }),
        clicks = norm(series.map { it.clicks }),
        favorites = norm(series.map { it.favorites }),
        revenue = normDouble(series.map { it.revenue }),
        labels = series.map { it.date }
    )
}

@Composable
private fun DashboardHeader(overview: DashboardOverview?, fallbackViews: Int, productsCount: Int, reelsCount: Int) {
    val totals = overview?.totals
    val growth = overview?.growth
    val viewsValue = totals?.views?.let { formatCount(it) } ?: "$fallbackViews"
    val clicksValue = totals?.let { formatCount(it.clicks) } ?: "—"
    val ordersValue = totals?.let { formatCount(it.orders) } ?: "—"
    val revenueValue = totals?.let { String.format("%.0f %s", it.revenue, it.currency) } ?: "—"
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
            Surface(
                shape = CircleShape,
                color = Brand.copy(alpha = 0.1f),
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_statistik),
                        contentDescription = "إحصائيات",
                        tint = Brand,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            MiniStatCard("المشاهدات", viewsValue, Blue1, Icons.Default.Visibility, Modifier.weight(1f), growth = growth?.views)
            MiniStatCard("النقرات", clicksValue, Purple1, Icons.Default.TouchApp, Modifier.weight(1f), growth = growth?.clicks)
            MiniStatCard("الطلبات", ordersValue, Orange1, Icons.Default.ShoppingCart, Modifier.weight(1f), growth = growth?.orders)
            MiniStatCard("الإيراد", revenueValue, Green1, Icons.Default.Payments, Modifier.weight(1f), growth = growth?.revenue)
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
                    text = (if (positive) "+" else "") + String.format("%.1f%%", growth),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (positive) Green1 else Red1
                )
            }
        }
    }
}

@Composable
private fun LiveStatsSection(liveViews: Int, liveLikes: Int, isConnected: Boolean, followersCount: Int, totalViews: Int) {
    val pulseAlpha = remember { Animatable(0.3f) }
    LaunchedEffect(Unit) {
        while (true) { pulseAlpha.animateTo(1f, tween(1000)); pulseAlpha.animateTo(0.3f, tween(1000)) }
    }
    val dotColor = if (isConnected) Green1 else Red1

    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(modifier = Modifier.size(10.dp).background(dotColor.copy(alpha = pulseAlpha.value), CircleShape))
            Text(if (isConnected) "مباشر (WebSocket)" else "جاري الاتصال...", color = dotColor, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            LiveStatCard(title = "مشاهدات الآن", value = "$liveViews", icon = Icons.Rounded.Visibility, color = Blue1, modifier = Modifier.weight(1f))
            LiveStatCard(title = "إعجابات الآن", value = "$liveLikes", icon = Icons.Rounded.Favorite, color = Red1, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {

            LiveStatCard(title = "المتابعون", value = "$followersCount", icon = Icons.Rounded.Person, color = Purple1, modifier = Modifier.weight(1f))
            LiveStatCard(title = "مجموع المشاهدات", value = "$totalViews", icon = Icons.Rounded.BarChart, color = Orange1, modifier = Modifier.weight(1f))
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
                color = if (isSelected) Brand else Color.Transparent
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
private fun SingleChartWithRatio(data: DashboardChartData, period: TimePeriod, totalViews: Long, totalLikes: Long) {
    val animProgress = remember { Animatable(0f) }
    LaunchedEffect(data) { animProgress.snapTo(0f); animProgress.animateTo(1f, tween(1200)) }

    val donutProgress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { donutProgress.snapTo(0f); donutProgress.animateTo(1f, tween(1500, delayMillis = 300)) }

    val combinedTotal = totalViews + totalLikes
    val viewsPercent = if (combinedTotal > 0) totalViews.toFloat() / combinedTotal else 0.5f
    val likesPercent = if (combinedTotal > 0) totalLikes.toFloat() / combinedTotal else 0.5f

    val centerTextColor = LocalAppColors.current.onSurface.toArgb()

    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        Text("أداء التفاعل", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = LocalAppColors.current.onBackground)

        Spacer(Modifier.height(12.dp))

        Box(
            modifier = Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(AppRadius.md))
                .background(LocalAppColors.current.surfaceVariant).padding(start = 8.dp, end = 12.dp, top = 16.dp, bottom = 24.dp)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width; val h = size.height
                val stepX = w / (data.labels.size.coerceAtLeast(2) - 1).toFloat()

                val gridPaint = android.graphics.Paint().apply { color = android.graphics.Color.DKGRAY; strokeWidth = 2f }
                val textPaint = android.graphics.Paint().apply { color = android.graphics.Color.LTGRAY; textSize = 24f; textAlign = android.graphics.Paint.Align.CENTER }

                for (i in 0..4) {
                    val y = h - (i * (h / 4))
                    drawLine(Color(0xFF38383A), Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                }

                data.labels.forEachIndexed { i, label ->
                    if (i % (data.labels.size / 4).coerceAtLeast(1) == 0 || i == data.labels.size - 1) {
                        drawContext.canvas.nativeCanvas.drawText(label, i * stepX, h + 40f, textPaint)
                    }
                }

                fun drawChartLine(lineData: List<Float>, color: Color) {
                    if (lineData.isEmpty()) return
                    val points = lineData.mapIndexed { i, v -> Offset(i * stepX, h - (v.coerceIn(0f, 1f) * h * animProgress.value)) }
                    val linePath = Path().apply {
                        moveTo(points[0].x, points[0].y)
                        for (i in 1 until points.size) {
                            val prev = points[i - 1]; val curr = points[i]
                            val cx = (prev.x + curr.x) / 2
                            cubicTo(cx, prev.y, cx, curr.y, curr.x, curr.y)
                        }
                    }
                    drawPath(linePath, color = color, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
                    points.forEach { p -> drawCircle(color, 2.5.dp.toPx(), p) }
                }

                drawChartLine(data.views, Blue1)
                drawChartLine(data.clicks, Purple1)
                drawChartLine(data.favorites, Red1)
                drawChartLine(data.revenue, Green1)
            }
        }

        Spacer(Modifier.height(8.dp))

        Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
            ChartLegendItem("المشاهدات", Blue1)
            ChartLegendItem("النقرات", Purple1)
            ChartLegendItem("الإعجابات", Red1)
            ChartLegendItem("الإيراد", Green1)
        }

        Spacer(Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(AppRadius.md))
                    .background(LocalAppColors.current.surfaceVariant).padding(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.weight(1f).aspectRatio(1f)) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val canvasW = size.width; val canvasH = size.height
                            val radius = minOf(canvasW, canvasH) / 2 * 0.8f
                            val center = Offset(canvasW / 2, canvasH / 2)
                            val strokeWidth = radius * 0.35f

                            val viewsSweep = 360f * viewsPercent * donutProgress.value
                            drawArc(
                                color = Blue1,
                                startAngle = -90f, sweepAngle = viewsSweep,
                                useCenter = false,
                                topLeft = Offset(center.x - radius + strokeWidth / 2, center.y - radius + strokeWidth / 2),
                                size = Size(2 * radius - strokeWidth, 2 * radius - strokeWidth),
                                style = Stroke(strokeWidth, cap = StrokeCap.Butt)
                            )

                            val likesSweep = 360f * likesPercent * donutProgress.value
                            drawArc(
                                color = Red1,
                                startAngle = -90f + viewsSweep, sweepAngle = likesSweep,
                                useCenter = false,
                                topLeft = Offset(center.x - radius + strokeWidth / 2, center.y - radius + strokeWidth / 2),
                                size = Size(2 * radius - strokeWidth, 2 * radius - strokeWidth),
                                style = Stroke(strokeWidth, cap = StrokeCap.Butt)
                            )

                            val centerText = "${(viewsPercent * 100).toInt()}%"
                            drawContext.canvas.apply {
                                val textPaint = android.graphics.Paint().apply {
                                    color = centerTextColor
                                    textSize = 28.dp.toPx()
                                    textAlign = android.graphics.Paint.Align.CENTER
                                    isFakeBoldText = true
                                }
                                drawContext.canvas.nativeCanvas.drawText(centerText, center.x, center.y + 10.dp.toPx(), textPaint)
                            }
                        }
                    }

                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        ChartLegendItem("مشاهدات ${(viewsPercent * 100).toInt()}%", Blue1)
                        ChartLegendItem("إعجابات ${(likesPercent * 100).toInt()}%", Red1)
                    }
                }
            }
        }
    }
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
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("نظرة عامة", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = LocalAppColors.current.onBackground)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OverviewCard("المنتجات", "$productsCount", Blue1, Modifier.weight(1f))
            OverviewCard("الريلز", "$reelsCount", Purple1, Modifier.weight(1f))
            OverviewCard("الإعجابات", "$totalLikes", Red1, Modifier.weight(1f))
            OverviewCard("الإيرادات", String.format("%.0f $currency", totalRevenue), Green1, Modifier.weight(1f))
        }
    }
}

@Composable
private fun OverviewCard(title: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.clip(RoundedCornerShape(10.dp)).background(LocalAppColors.current.surfaceVariant)
            .border(0.5.dp, Color.White.copy(alpha = 0.05f), RoundedCornerShape(10.dp)).padding(10.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 10.sp, color = LocalAppColors.current.onSurfaceMuted)
            Text(value, fontSize = 16.sp, fontWeight = FontWeight.Black, color = LocalAppColors.current.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PeriodInsightsSection(overview: DashboardOverview) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("مؤشرات الفترة", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = LocalAppColors.current.onBackground)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OverviewCard("معدل النقر", String.format("%.1f%%", overview.rates.ctr * 100), Blue1, Modifier.weight(1f))
            OverviewCard("التحويل", String.format("%.1f%%", overview.rates.conversion * 100), Green1, Modifier.weight(1f))
            OverviewCard("منتجات نشطة", "${overview.totals.activeProducts}", Purple1, Modifier.weight(1f))
            OverviewCard("جديدة", "${overview.totals.newProducts}", Orange1, Modifier.weight(1f))
        }
    }
}

@Composable
private fun TopProductsSection(products: List<DashboardTopProduct>) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(
            "أفضل المنتجات",
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            color = LocalAppColors.current.onBackground,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        Spacer(Modifier.height(10.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(products, key = { it.productId }) { product ->
                Column(
                    modifier = Modifier
                        .width(150.dp)
                        .shadow(3.dp, RoundedCornerShape(10.dp))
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
                            Icon(Icons.Rounded.Visibility, contentDescription = "مشاهدات", tint = Blue1, modifier = Modifier.size(12.dp))
                            Text(formatCount(product.views), color = LocalAppColors.current.onSurfaceMuted, fontSize = 11.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Icon(Icons.Rounded.TouchApp, contentDescription = "نقرات", tint = Purple1, modifier = Modifier.size(12.dp))
                            Text(formatCount(product.clicks), color = LocalAppColors.current.onSurfaceMuted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

private fun formatCount(value: Long): String = when {
    value >= 1_000_000 -> String.format("%.1fM", value / 1_000_000.0)
    value >= 10_000 -> String.format("%.1fk", value / 1_000.0)
    else -> value.toString()
}

@Composable
private fun TopPerformingReelsSection(reels: List<ReelEntity>) {
    Column(modifier = Modifier.padding(vertical = 12.dp)) {
        Text("الريلزات البارزة", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = LocalAppColors.current.onBackground, modifier = Modifier.padding(horizontal = 16.dp))
        Spacer(Modifier.height(10.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(reels, key = { it.id }) { reel ->
                Box(modifier = Modifier.width(130.dp).height(180.dp).shadow(3.dp, RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).background(Color.DarkGray)) {
                    if (reel.thumbnailUri.isNotBlank()) {

                        coil3.compose.AsyncImage(
                            model = coil3.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current).data(reel.thumbnailUri).crossfade(true).size(480, 480).build(),
                            placeholder = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder),
                            error = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder),
                            contentDescription = "صورة الريل المصغّرة", modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    }
                    Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)))))
                    Column(modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)) {
                        Text(reel.description, color = Color.White, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {

                            Icon(Icons.Rounded.Visibility, contentDescription = "مشاهدات", tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(10.dp))
                            Text("${reel.viewsCount}", color = LocalAppColors.current.onSurfaceMuted, fontSize = 10.sp)
                            Icon(Icons.Rounded.Favorite, contentDescription = "إعجابات", tint = Red1, modifier = Modifier.size(10.dp))
                            Text("${reel.likesCount}", color = LocalAppColors.current.onSurfaceMuted, fontSize = 10.sp)
                        }
                    }
                }
            }
        }
    }
}
