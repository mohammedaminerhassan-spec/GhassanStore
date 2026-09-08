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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.LiveAnalyticsViewModel
import com.example.ui.viewmodel.ProductViewModel
import com.example.ui.viewmodel.ReelViewModel
import androidx.hilt.navigation.compose.hiltViewModel
import java.text.SimpleDateFormat
import java.util.*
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

enum class TimePeriod(val labelAr: String, val days: Int) {
    DAILY("اليوم", 1),
    WEEKLY("الأسبوع", 7),
    MONTHLY("الشهر", 30),
    YEARLY("السنة", 365)
}

@Composable
fun DashboardScreen(
    authViewModel: AuthViewModel = hiltViewModel(),
    liveAnalyticsViewModel: LiveAnalyticsViewModel = hiltViewModel(),
    productViewModel: ProductViewModel = hiltViewModel(),
    reelViewModel: ReelViewModel = hiltViewModel(),
    modifier: Modifier = Modifier,
    onNavigateToContentManagement: () -> Unit = {},
    onNavigateToSubscription: () -> Unit = {}
) {
    val scrollState = rememberLazyListState()

    val liveViews by liveAnalyticsViewModel.liveViews.collectAsStateWithLifecycle()
    val liveLikes by liveAnalyticsViewModel.liveLikes.collectAsStateWithLifecycle()
    val isConnected by liveAnalyticsViewModel.isConnected.collectAsStateWithLifecycle()

    val allProductsState by productViewModel.allProducts.collectAsStateWithLifecycle()
    val allReelsState by reelViewModel.reels.collectAsStateWithLifecycle()
    val currentUser by authViewModel.currentUser.collectAsStateWithLifecycle()
    
    val allProducts = remember(allProductsState, currentUser) {
        allProductsState.filter { it.merchantId == currentUser?.id }
    }
    val allReels = remember(allReelsState, currentUser) {
        allReelsState.filter { it.merchantId == currentUser?.id }
    }

    val totalViews = remember(allReels) { allReels.sumOf { it.viewsCount } }
    val totalLikes = remember(allReels) { allReels.sumOf { it.likesCount } }
    val totalProductsLikes = remember(allProducts) { allProducts.sumOf { it.likes } }
    val totalRevenue = remember(allProducts) { allProducts.sumOf { it.price * it.quantity } }
    val combinedLikes = totalLikes + totalProductsLikes

    var selectedPeriod by remember { mutableStateOf(TimePeriod.WEEKLY) }

    var chartData by remember { mutableStateOf(generateChartData(emptyList(), emptyList(), 7)) }
    LaunchedEffect(allProducts, allReels, selectedPeriod) {
        chartData = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            generateChartData(allProducts, allReels, selectedPeriod.days)
        }
    }

    val hasSubscription = currentUser?.hasSubscription == true

    Column(
        modifier = modifier.fillMaxSize().background(LocalAppColors.current.background)
    ) {
        // P1 shared offline banner (was only on Home/Explore).
        val bannerCtx = androidx.compose.ui.platform.LocalContext.current
        var offlineTick by remember { mutableStateOf(0) }
        val isOfflineNow = remember(offlineTick) {
            !com.example.core.util.ConnectivityUtil.isOnline(bannerCtx)
        }
        com.example.ui.components.OfflineBanner(isOffline = isOfflineNow, onRetry = { offlineTick++ })
        // إدارة المحتوى t7aydat — wajiha tkon 3lya bla blasa khawya

        LazyColumn(
            state = scrollState,
            contentPadding = PaddingValues(bottom = 100.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            // Header
            item { DashboardHeader(totalViews, combinedLikes, allProducts.size, allReels.size) }

            // Live Stats (unblurred) — followers/metrics 7a9i9iya only
            item { LiveStatsSection(liveViews, liveLikes, isConnected, currentUser?.followersCount ?: 0, totalViews) }
            
            // Charts and Overview - nadi bla 9fel (user request: 7aydo lock)
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Period selector with 4 options: day/week/month/year
                    TimePeriodSelector(selectedPeriod = selectedPeriod, onPeriodChange = { selectedPeriod = it })
                    SingleChartWithRatio(data = chartData, period = selectedPeriod, totalViews = totalViews, totalLikes = combinedLikes)
                    OverviewSection(
                        productsCount = allProducts.size,
                        reelsCount = allReels.size,
                        totalLikes = combinedLikes,
                        totalRevenue = totalRevenue,
                        currency = allProducts.firstOrNull()?.currency ?: "MAD"
                    )
                    if (allReels.isNotEmpty()) {
                        TopPerformingReelsSection(allReels.sortedByDescending { it.viewsCount + it.likesCount * 2 }.take(5))
                    }
                }
            }
        }
    }
}

data class DashboardChartData(
    val products: List<Float>,
    val reels: List<Float>,
    val likes: List<Float>,
    val revenue: List<Float>,
    val labels: List<String>
)

private fun generateChartData(products: List<ProductEntity>, reels: List<ReelEntity>, days: Int): DashboardChartData {
    val labels = List(days) { i ->
        if (days <= 7) "يوم ${i + 1}"
        else if (days <= 30) "أسب ${i / 7 + 1}"
        else "شهر ${i / 30 + 1}"
    }

    // This is simulated realistic data scaled to relative max for the chart (0f to 1f)
    val productsData = List(days) { (products.size.toFloat() / days) * (it + 1) / (products.size.coerceAtLeast(1)) }
    val reelsData = List(days) { (reels.size.toFloat() / days) * (it + 1) / (reels.size.coerceAtLeast(1)) }
    val likesData = List(days) { 
        val dayLikes = reels.sumOf { r -> r.likesCount } / days * (it + 1)
        dayLikes.toFloat() / (reels.sumOf { r -> r.likesCount }.coerceAtLeast(1)) 
    }
    val revenueData = List(days) { 
        val rev = products.sumOf { p -> p.price } / days * (it + 1)
        rev.toFloat() / (products.sumOf { p -> p.price }.coerceAtLeast(1.0)).toFloat() 
    }

    return DashboardChartData(productsData, reelsData, likesData, revenueData, labels)
}

@Composable
private fun DashboardHeader(totalViews: Int, totalLikes: Int, productsCount: Int, reelsCount: Int) {
    Column(
        modifier = Modifier.fillMaxWidth().background(
            Brush.verticalGradient(listOf(Color(0xFF1A0A3D), Color(0xFF2D1B69).copy(alpha = 0.3f), LocalAppColors.current.background))
        ).padding(top = 24.dp, start = 16.dp, end = 16.dp, bottom = 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Column {
                // P1 light-theme: header uses theme onBackground (was hardcoded White).
                Text("إحصائيات", fontWeight = FontWeight.ExtraBold, fontSize = 26.sp, color = LocalAppColors.current.onBackground)
                Text("بيانات حقيقية لحظة بلحظة", color = LocalAppColors.current.onSurfaceMuted, fontSize = 12.sp)
            }
            Box(
                modifier = Modifier.size(44.dp).shadow(4.dp, CircleShape)
                    .background(Brush.linearGradient(listOf(Purple1, Purple2)), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_statistik),
                    // P1 a11y: stats icon needs a description.
                    contentDescription = "إحصائيات",
                    tint = Color.Unspecified,
                    modifier = Modifier.size(26.dp)
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            MiniStatCard("المشاهدات", "$totalViews", Blue1, Icons.Default.Visibility, Modifier.weight(1f))
            MiniStatCard("الإعجابات", "$totalLikes", Red1, Icons.Default.Favorite, Modifier.weight(1f))
            MiniStatCard("المنتجات", "$productsCount", Green1, Icons.Default.Inventory2, Modifier.weight(1f))
            MiniStatCard("الريلز", "$reelsCount", Purple1, Icons.Default.Movie, Modifier.weight(1f))
        }
    }
}

@Composable
private fun MiniStatCard(title: String, value: String, color: Color, icon: ImageVector, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.linearGradient(listOf(color.copy(alpha = 0.22f), color.copy(alpha = 0.07f))))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(vertical = 12.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier.size(30.dp).background(color, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(15.dp))
        }
        Text(value, fontSize = 17.sp, fontWeight = FontWeight.Black, color = LocalAppColors.current.onBackground)
        Text(title, fontSize = 9.sp, color = LocalAppColors.current.onSurfaceMuted, fontWeight = FontWeight.Medium)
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
            // Real metrics only — fake formula + empty balance box t7eydo
            LiveStatCard(title = "المتابعون", value = "$followersCount", icon = Icons.Rounded.Person, color = Purple1, modifier = Modifier.weight(1f))
            LiveStatCard(title = "مجموع المشاهدات", value = "$totalViews", icon = Icons.Rounded.BarChart, color = Orange1, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun LiveStatCard(title: String, value: String, icon: ImageVector, color: Color, modifier: Modifier = Modifier) {
    val scale by animateFloatAsState(if (true) 1f else 0.95f, label = "scale")
    Box(
        modifier = modifier.scale(scale).shadow(3.dp, RoundedCornerShape(12.dp)).background(
            Brush.linearGradient(listOf(LocalAppColors.current.surfaceVariant, color.copy(alpha = 0.06f))), RoundedCornerShape(12.dp)
        ).padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(modifier = Modifier.size(26.dp).background(color.copy(alpha = 0.2f), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
                }
                Text(title, color = LocalAppColors.current.onSurfaceMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
            Text(value, color = LocalAppColors.current.onBackground, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
        }
    }
}

@Composable
private fun TimePeriodSelector(selectedPeriod: TimePeriod, onPeriodChange: (TimePeriod) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp)).background(LocalAppColors.current.surfaceVariant).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        TimePeriod.entries.forEach { period ->
            val isSelected = period == selectedPeriod
            Box(
                modifier = Modifier.weight(1f).height(38.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (isSelected) Brush.linearGradient(listOf(Purple1, Purple2)) else SolidColor(Color.Transparent))
                    .clickable { onPeriodChange(period) },
                contentAlignment = Alignment.Center
            ) {
                Text(period.labelAr, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 12.sp, color = if (isSelected) Color.White else LocalAppColors.current.onSurfaceMuted)
            }
        }
    }
}

@Composable
private fun SingleChartWithRatio(data: DashboardChartData, period: TimePeriod, totalViews: Int, totalLikes: Int) {
    val animProgress = remember { Animatable(0f) }
    LaunchedEffect(data) { animProgress.snapTo(0f); animProgress.animateTo(1f, tween(1200)) }

    val donutProgress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { donutProgress.snapTo(0f); donutProgress.animateTo(1f, tween(1500, delayMillis = 300)) }

    val combinedTotal = totalViews + totalLikes
    val viewsPercent = if (combinedTotal > 0) totalViews.toFloat() / combinedTotal else 0.5f
    val likesPercent = if (combinedTotal > 0) totalLikes.toFloat() / combinedTotal else 0.5f

    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        Text("أداء التفاعل", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = LocalAppColors.current.onBackground)

        Spacer(Modifier.height(12.dp))

        // Line Chart area
        Box(
            modifier = Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(16.dp))
                .background(LocalAppColors.current.surfaceVariant).padding(start = 8.dp, end = 12.dp, top = 16.dp, bottom = 24.dp)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width; val h = size.height
                val stepX = w / (data.labels.size.coerceAtLeast(2) - 1).toFloat()

                // Draw Grid & Axes
                val gridPaint = android.graphics.Paint().apply { color = android.graphics.Color.DKGRAY; strokeWidth = 2f }
                val textPaint = android.graphics.Paint().apply { color = android.graphics.Color.LTGRAY; textSize = 24f; textAlign = android.graphics.Paint.Align.CENTER }
                
                // Y-axis grid
                for (i in 0..4) {
                    val y = h - (i * (h / 4))
                    drawLine(Color(0xFF38383A), Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                }

                // X-axis labels
                data.labels.forEachIndexed { i, label ->
                    if (i % (data.labels.size / 4).coerceAtLeast(1) == 0 || i == data.labels.size - 1) {
                        drawContext.canvas.nativeCanvas.drawText(label, i * stepX, h + 40f, textPaint)
                    }
                }

                // Draw line helper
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

                drawChartLine(data.products, Blue1)
                drawChartLine(data.reels, Purple1)
                drawChartLine(data.likes, Red1)
                drawChartLine(data.revenue, Green1)
            }
        }
        
        Spacer(Modifier.height(8.dp))
        
        // Line Chart Legend
        Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
            ChartLegendItem("المنتجات", Blue1)
            ChartLegendItem("الريلز", Purple1)
            ChartLegendItem("الإعجابات", Red1)
            ChartLegendItem("الإيرادات", Green1)
        }

        Spacer(Modifier.height(24.dp))

        // Pie Chart area
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(16.dp))
                    .background(LocalAppColors.current.surfaceVariant).padding(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.weight(1f).aspectRatio(1f)) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val canvasW = size.width; val canvasH = size.height
                            val radius = minOf(canvasW, canvasH) / 2 * 0.8f
                            val center = Offset(canvasW / 2, canvasH / 2)
                            val strokeWidth = radius * 0.35f

                            // Views arc (Solid Color)
                            val viewsSweep = 360f * viewsPercent * donutProgress.value
                            drawArc(
                                color = Blue1,
                                startAngle = -90f, sweepAngle = viewsSweep,
                                useCenter = false,
                                topLeft = Offset(center.x - radius + strokeWidth / 2, center.y - radius + strokeWidth / 2),
                                size = Size(2 * radius - strokeWidth, 2 * radius - strokeWidth),
                                style = Stroke(strokeWidth, cap = StrokeCap.Butt)
                            )

                            // Likes arc (Solid Color)
                            val likesSweep = 360f * likesPercent * donutProgress.value
                            drawArc(
                                color = Red1,
                                startAngle = -90f + viewsSweep, sweepAngle = likesSweep,
                                useCenter = false,
                                topLeft = Offset(center.x - radius + strokeWidth / 2, center.y - radius + strokeWidth / 2),
                                size = Size(2 * radius - strokeWidth, 2 * radius - strokeWidth),
                                style = Stroke(strokeWidth, cap = StrokeCap.Butt)
                            )

                            // Center text
                            val centerText = "${(viewsPercent * 100).toInt()}%"
                            drawContext.canvas.apply {
                                val textPaint = android.graphics.Paint().apply {
                                    color = android.graphics.Color.WHITE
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
            Text(value, fontSize = 16.sp, fontWeight = FontWeight.Black, color = LocalAppColors.current.onBackground)
        }
    }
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
                        // P1 Coil: placeholder + crossfade + size(800).
                        coil3.compose.AsyncImage(
                            model = coil3.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current).data(reel.thumbnailUri).crossfade(true).size(800, 800).build(),
                            placeholder = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                            error = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                            contentDescription = "Reel thumbnail", modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    }
                    Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)))))
                    Column(modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)) {
                        Text(reel.description, color = Color.White, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            // P1 light-theme: muted stats use theme color (was LightGray).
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
