package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material3.*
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
import androidx.hilt.navigation.compose.hiltViewModel
import java.text.SimpleDateFormat
import java.util.*

import androidx.lifecycle.compose.collectAsStateWithLifecycle
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrdersScreen(
    ordersViewModel: com.example.ui.viewmodel.OrdersViewModel = hiltViewModel(),
    onBack: () -> Unit,
    onProductClick: (String) -> Unit = {}
) {
    val orders by ordersViewModel.orders.collectAsStateWithLifecycle()
    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            TopAppBar(
                title = { Text("طلباتي", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = LocalAppColors.current.onSurface) },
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
            // P1 shared offline banner (was only on Home/Explore).
            val bannerCtx = androidx.compose.ui.platform.LocalContext.current
            var offlineTick by remember { mutableStateOf(0) }
            val isOfflineNow = remember(offlineTick) {
                !com.example.core.util.ConnectivityUtil.isOnline(bannerCtx)
            }
            com.example.ui.components.OfflineBanner(isOffline = isOfflineNow, onRetry = { offlineTick++ })
        if (orders.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().background(LocalAppColors.current.background), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(modifier = Modifier.size(80.dp).clip(RoundedCornerShape(20.dp)).background(BrandLight.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.ShoppingBag, contentDescription = null, tint = BrandLight, modifier = Modifier.size(40.dp))
                    }
                    Text("لا توجد طلبات بعد", color = LocalAppColors.current.onSurface, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("طلباتك ستظهر هنا بعد الشراء", color = LocalAppColors.current.onSurface.copy(alpha = 0.6f), fontSize = 13.sp)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().background(LocalAppColors.current.background),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(orders, key = { it.id }) { order ->
                    OrderCard(order = order, onProductClick = onProductClick, onRemove = { ordersViewModel.removeOrder(order.id) })
                }
            }
        }
        } // Column (offline banner + content)
    }
}

@Composable
private fun OrderCard(order: com.example.data.repository.Order, onProductClick: (String) -> Unit, onRemove: () -> Unit) {
    val date = remember(order.createdAt) {
        SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(order.createdAt))
    }
    val statusColor = when (order.status) {
        "shipped" -> Color(0xFF3B82F6)
        "delivered" -> Color(0xFF10B981)
        else -> Color(0xFFF59E0B)
    }
    val statusText = when (order.status) {
        "shipped" -> "قيد التوصيل"
        "delivered" -> "تم التوصيل"
        else -> "قيد المعالجة"
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(LocalAppColors.current.surface)
            .border(1.dp, LocalAppColors.current.onSurface.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
            .padding(12.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = order.product.logoUri.ifBlank { order.product.barcodeImageUri },
                contentDescription = order.product.title,
                modifier = Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)).background(Color.White),
                contentScale = ContentScale.Crop
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(order.product.title, color = LocalAppColors.current.onSurface, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
                Text("${order.product.price} ${order.product.currency} × ${order.quantity}", color = BrandLight, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(date, color = LocalAppColors.current.onSurface.copy(alpha = 0.5f), fontSize = 11.sp)
                Box(modifier = Modifier.background(statusColor.copy(alpha = 0.15f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp)) {
                    Text(statusText, color = statusColor, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
            TextButton(onClick = onRemove) {
                Text("حذف", color = Color(0xFFEF4444), fontSize = 12.sp)
            }
        }
    }
}
