package com.example.ui.screens
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.data.repository.OrdersRepository
import com.example.ui.theme.*
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import java.text.SimpleDateFormat
import java.util.*
import com.example.ui.components.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrdersScreen(
    ordersViewModel: com.example.ui.viewmodel.OrdersViewModel = hiltViewModel(),
    onBack: () -> Unit,
    onProductClick: (String) -> Unit = {}
) {
    val orders by ordersViewModel.orders.collectAsStateWithLifecycle()
    val isLoading by ordersViewModel.isLoading.collectAsStateWithLifecycle()
    val loadError by ordersViewModel.error.collectAsStateWithLifecycle()
    var pendingCancelOrder by remember { mutableStateOf<com.example.data.repository.Order?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) { ordersViewModel.refresh() }
    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            TopAppBar(
                title = { Text("طلباتي", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, color = LocalAppColors.current.onSurface) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = LocalAppColors.current.onSurface)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalAppColors.current.background)
            )
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            val isOfflineNow by com.example.ui.components.rememberIsOffline()
            com.example.ui.components.OfflineBanner(isOffline = isOfflineNow, onRetry = { ordersViewModel.refresh() })
            if (isLoading && orders.isEmpty()) {
                // Skeleton rows instead of a bare spinner.
                com.example.ui.components.ShimmerEffectHost {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(5) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(92.dp)
                                    .clip(RoundedCornerShape(AppRadius.md))
                                    .shimmerEffect()
                            )
                        }
                    }
                }
            } else if (loadError != null && orders.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = loadError ?: "",
                            color = MaterialTheme.colorScheme.error,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { ordersViewModel.refresh() }) { Text("إعادة المحاولة") }
                    }
                }
            } else if (orders.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyState(
                        icon = Icons.Default.ShoppingBag,
                        title = "لا توجد طلبات بعد",
                        subtitle = "طلباتك ستظهر هنا بعد تأكيد الشراء"
                    )
                }
            } else {
                PullToRefreshBox(
                    isRefreshing = isLoading,
                    onRefresh = { ordersViewModel.refresh() },
                    modifier = Modifier.fillMaxSize()
                ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(orders, key = { it.id }) { order ->
                            OrderCard(order = order, onProductClick = onProductClick, onRemove = {
                                // Server orders go through a real cancel (restock +
                                // cross-device sync); only never-sent local orders
                                // are removed locally. (Was: local-only filter that
                                // resurrected on every refresh.)
                                if (order.status == "pending_sync") ordersViewModel.removeOrder(order.id)
                                else pendingCancelOrder = order
                            })
                        }
                    }
                }
            }
        }
    }
    pendingCancelOrder?.let { order ->
        AlertDialog(
            onDismissRequest = { pendingCancelOrder = null },
            containerColor = LocalAppColors.current.surface,
            shape = RoundedCornerShape(20.dp),
            title = { Text("إلغاء الطلب", fontWeight = FontWeight.Bold, color = LocalAppColors.current.onBackground) },
            text = { Text("هل تريد إلغاء طلب «${order.product.title}»؟ سيتم إرجاع الكمية إلى المخزون وإشعار البائع.", style = MaterialTheme.typography.bodySmall, color = LocalAppColors.current.onSurfaceMuted) },
            confirmButton = {
                Button(
                    onClick = { pendingCancelOrder = null; ordersViewModel.cancelOrder(order.id) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    shape = RoundedCornerShape(12.dp)
                ) { Text("إلغاء الطلب", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingCancelOrder = null }, shape = RoundedCornerShape(12.dp)) {
                    Text("تراجع")
                }
            }
        )
    }
}
@Composable
private fun OrderCard(order: com.example.data.repository.Order, onProductClick: (String) -> Unit, onRemove: () -> Unit) {
    val date = remember(order.createdAt) {
        SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(order.createdAt))
    }
    val statusColor = when (order.status) {
        "shipped" -> Accent
        "delivered" -> Success
        "cancelled" -> LocalAppColors.current.error
        else -> Warning
    }
    val statusText = when (order.status) {
        "shipped" -> "قيد التوصيل"
        "delivered" -> "تم التوصيل"
        "confirmed" -> "تم تأكيد الطلب"
        "cancelled" -> "تم إلغاء الطلب"
        "pending_sync" -> "في انتظار الاتصال لإرسال الطلب"
        else -> "قيد المعالجة"
    }
    Surface(
        shape = RoundedCornerShape(AppRadius.md),
        color = LocalAppColors.current.surfaceVariant,
        // Full-card clickable (was: only image + text column bypassed).
        modifier = Modifier.fillMaxWidth().clickable { onProductClick(order.product.id) }
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AsyncImage(
                model = rememberThumbRequest(order.product.logoUri.ifBlank { order.product.barcodeImageUri }, 192),
                contentDescription = order.product.title,
                modifier = Modifier
                    .size(60.dp)
                    .clip(RoundedCornerShape(AppRadius.sm))
                    .background(Color.White)
                    .clickable { onProductClick(order.product.id) },
                contentScale = ContentScale.Crop
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(AppRadius.sm))
                    .clickable { onProductClick(order.product.id) }
                    .padding(vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = order.product.title,
                    color = LocalAppColors.current.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1
                )
                Text(
                    text = remember(order.product.price, order.product.currency, order.quantity) {
                        val total = formatPrice(order.product.price * order.quantity, order.product.currency)
                        if (order.quantity > 1) "$total (${formatPrice(order.product.price, order.product.currency)} × ${order.quantity})"
                        else total
                    },
                    color = Brand,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(date, color = LocalAppColors.current.onSurfaceMuted, style = MaterialTheme.typography.labelSmall)
                Surface(
                    shape = RoundedCornerShape(AppRadius.xs),
                    color = statusColor.copy(alpha = 0.12f),
                    modifier = Modifier.padding(top = 2.dp)
                ) {
                    Text(
                        text = statusText,
                        color = statusColor,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            // Cancel is only meaningful before fulfillment; delivered,
            // shipped and already-cancelled orders offer no destructive action.
            if (order.status == "confirmed" || order.status == "pending_sync") {
                TextButton(
                    onClick = onRemove,
                    colors = ButtonDefaults.textButtonColors(contentColor = Error),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    // Label matches the action: a server order is CANCELLED
                    // (restocked), only a never-sent local order is deleted.
                    Text(
                        text = if (order.status == "pending_sync") "حذف" else "إلغاء الطلب",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
