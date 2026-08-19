package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.example.core.util.GeoUtils
import com.example.ui.components.OsmMapView
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.theme.*
import com.example.ui.viewmodel.ProductViewModel
import androidx.hilt.navigation.compose.hiltViewModel
import org.osmdroid.util.GeoPoint
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProductDetailsScreen(
    productViewModel: ProductViewModel = hiltViewModel(),
    productId: String,
    onBack: () -> Unit,
    onOpenQrScanner: (() -> Unit)? = null,
    onOpenProduct: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val products by productViewModel.products.collectAsState()
    val product = products.find { it.id == productId }

    if (product == null) {
        Box(modifier = modifier.fillMaxSize().background(LocalAppColors.current.background), contentAlignment = Alignment.Center) {
            Text("المنتج غير موجود", color = Color.White)
        }
        return
    }

    val images = remember(product) {
        buildList {
            if (product.logoUri.isNotBlank() && product.logoUri != "default_logo") add(product.logoUri)
            if (product.imagesUris.isNotBlank()) addAll(product.imagesUris.split(","))
        }.distinct()
    }

    val hasLocation = product.latitude != 0.0 || product.longitude != 0.0
    val whatsappNumber = product.whatsappNumber.ifBlank { product.merchantPhone }
    val hasSocial = whatsappNumber.isNotBlank() || product.facebookLink.isNotBlank() || product.instagramLink.isNotBlank()

    var showMapDialog by remember { mutableStateOf(false) }

    // ── Location dialog content (map + GPS + address) ───────
    if (showMapDialog) {
        ProductLocationDialog(
            productTitle = product.title,
            latitude = product.latitude,
            longitude = product.longitude,
            savedAddress = product.address,
            commercialZone = product.commercialZone,
            onDismiss = { showMapDialog = false }
        )
    }

    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            TopAppBar(
                title = { Text("تفاصيل المنتج", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Color.White) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = Color.White)
                    }
                },
                actions = {
                    if (onOpenQrScanner != null) {
                        IconButton(onClick = onOpenQrScanner) {
                            Icon(Icons.Default.QrCodeScanner, contentDescription = "مسح رمز QR", tint = Color.White)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalAppColors.current.background)
            )
        },
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LocalAppColors.current.surfaceVariant)
                    .padding(16.dp)
            ) {
                PrimaryButton(
                    text = "تواصل عبر الواتساب",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val msg = "مرحباً، أنا مهتم بهذا المنتج: ${product.title}"
                        try {
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                data = Uri.parse("https://api.whatsapp.com/send?phone=${whatsappNumber}&text=${java.net.URLEncoder.encode(msg, "UTF-8")}")
                            }
                            context.startActivity(intent)
                        } catch (e: Exception) {
                            // Whatsapp not found
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
        ) {
            // ── Image Carousel ─────────────────────────────────
            val pagerState = rememberPagerState(pageCount = { images.size })
            Box(modifier = Modifier.fillMaxWidth().height(300.dp)) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize()
                ) { page ->
                    AsyncImage(
                        model = images[page],
                        contentDescription = "Product Image",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                if (images.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 16.dp),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        repeat(images.size) { iteration ->
                            val color = if (pagerState.currentPage == iteration) BrandLight else Color.White.copy(alpha = 0.5f)
                            val width = if (pagerState.currentPage == iteration) 20.dp else 8.dp
                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .clip(CircleShape)
                                    .background(color)
                                    .height(8.dp)
                                    .width(width)
                            )
                        }
                    }
                }
            }

            // ── Title + price ──────────────────────────────────
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = product.title,
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${product.price} ${product.currency}",
                        color = Color(0xFFC5A862),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .background(Color(0xFF8B5CF6).copy(alpha = 0.2f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = product.category,
                            color = Color(0xFF8B5CF6),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Star, null, tint = Color(0xFFF59E0B), modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(2.dp))
                        Text(
                            text = String.format("%.1f", product.rating),
                            color = Color(0xFFF59E0B),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                // ── Description ────────────────────────────────
                Text("الوصف", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = product.description.ifEmpty { "لا يوجد وصف لهذا المنتج." },
                    color = Color.LightGray,
                    fontSize = 14.sp,
                    lineHeight = 22.sp
                )

                // ── Location section ────────────────────────────
                if (hasLocation) {
                    Spacer(modifier = Modifier.height(24.dp))
                    Text("الموقع الجغرافي", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(LocalAppColors.current.surface)
                            .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(16.dp))
                            .clickable { showMapDialog = true }
                            .padding(14.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Icon(Icons.Default.LocationOn, null, tint = BrandLight, modifier = Modifier.size(22.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = product.address.ifBlank { "عرض الموقع على الخريطة" },
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    if (product.commercialZone.isNotBlank()) {
                                        Text(
                                            text = "منطقة تجارية: ${product.commercialZone}",
                                            color = BrandLight.copy(alpha = 0.9f),
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                                Icon(Icons.Default.ChevronRight, null, tint = Color.White.copy(alpha = 0.4f))
                            }
                            Text(
                                text = GeoUtils.formatCoordinates(product.latitude, product.longitude),
                                color = Color.White.copy(alpha = 0.5f),
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                // ── Contact & social links ─────────────────────
                if (hasSocial) {
                    Spacer(modifier = Modifier.height(24.dp))
                    Text("تواصل مع البائع", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (whatsappNumber.isNotBlank()) {
                            ContactChip(
                                modifier = Modifier.weight(1f),
                                label = "واتساب",
                                sub = whatsappNumber,
                                icon = Icons.Default.Chat,
                                color = Color(0xFF25D366),
                                onClick = {
                                    try {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=$whatsappNumber")))
                                    } catch (_: Exception) {}
                                }
                            )
                        }
                        if (product.facebookLink.isNotBlank()) {
                            ContactChip(
                                modifier = Modifier.weight(1f),
                                label = "فيسبوك",
                                sub = "الصفحة الرسمية",
                                icon = Icons.Default.ThumbUp,
                                color = Color(0xFF1877F2),
                                onClick = {
                                    try {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(product.facebookLink)))
                                    } catch (_: Exception) {}
                                }
                            )
                        }
                        if (product.instagramLink.isNotBlank()) {
                            ContactChip(
                                modifier = Modifier.weight(1f),
                                label = "انستغرام",
                                sub = "الحساب الرسمي",
                                icon = Icons.Default.CameraAlt,
                                color = Color(0xFFE1306C),
                                onClick = {
                                    try {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(product.instagramLink)))
                                    } catch (_: Exception) {}
                                }
                            )
                        }
                    }
                }

                // ── Seller ─────────────────────────────────────
                Spacer(modifier = Modifier.height(24.dp))
                Text("البائع", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = product.merchantName,
                    color = Color.LightGray,
                    fontSize = 14.sp
                )

                Spacer(modifier = Modifier.height(60.dp))
            }
        }
    }
}

@Composable
private fun ContactChip(
    modifier: Modifier,
    label: String,
    sub: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    color: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(LocalAppColors.current.surface)
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(color.copy(alpha = 0.2f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = color, modifier = Modifier.size(20.dp))
        }
        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(sub, color = Color.White.copy(alpha = 0.5f), fontSize = 9.sp, maxLines = 1)
    }
}

/** Full-screen map dialog: product location marker + GPS "موقعي" + detailed address. */
@Composable
private fun ProductLocationDialog(
    productTitle: String,
    latitude: Double,
    longitude: Double,
    savedAddress: String,
    commercialZone: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val productPoint = remember(latitude, longitude) { GeoPoint(latitude, longitude) }

    var myLocation by remember { mutableStateOf<GeoPoint?>(null) }
    var myLocationAddress by remember { mutableStateOf("") }
    var detailedAddress by remember { mutableStateOf(savedAddress) }
    var isLocating by remember { mutableStateOf(false) }
    var hasLocationPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        )
    }

    // Reverse geocode the product's coordinates for a precise address
    LaunchedEffect(latitude, longitude) {
        GeoUtils.reverseGeocode(latitude, longitude)?.let { addr ->
            if (detailedAddress.isBlank() || detailedAddress == savedAddress) {
                detailedAddress = addr
            }
        }
    }

    fun locateMe() {
        scope.launch {
            isLocating = true
            val loc = GeoUtils.getCurrentLocation(context)
            isLocating = false
            if (loc != null) {
                val gp = GeoPoint(loc.latitude, loc.longitude)
                myLocation = gp
                GeoUtils.reverseGeocode(loc.latitude, loc.longitude)?.let { myLocationAddress = it }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasLocationPermission = granted
        if (granted) locateMe()
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = LocalAppColors.current.background,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(560.dp)
                    .padding(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.LocationOn, null, tint = BrandLight, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "موقع المنتج",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp
                        )
                        Text(
                            productTitle,
                            color = Color.White.copy(alpha = 0.6f),
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text("إغلاق", color = BrandLight)
                    }
                }

                Spacer(Modifier.height(12.dp))

                // ── Map ─────────────────────────────────────────
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(16.dp))
                ) {
                    OsmMapView(
                        center = productPoint,
                        markers = buildList {
                            add(productPoint)
                            myLocation?.let { add(it) }
                        },
                        enabled = false
                    )

                    // Legend
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LegendDot(Color(0xFF7C3AED), "موقع المنتج")
                        if (myLocation != null) LegendDot(Color(0xFF10B981), "موقعك الحالي")
                    }

                    // GPS button
                    FloatingActionButton(
                        onClick = {
                            if (!hasLocationPermission) {
                                permissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                            } else {
                                locateMe()
                            }
                        },
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(12.dp),
                        containerColor = Color(0xFF10B981),
                        contentColor = Color.White,
                        shape = CircleShape,
                        elevation = FloatingActionButtonDefaults.elevation(6.dp)
                    ) {
                        if (isLocating) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(20.dp)
                            )
                        } else {
                            Icon(Icons.Default.MyLocation, contentDescription = "تحديد موقعي")
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                // ── Address card ────────────────────────────────
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(LocalAppColors.current.surface)
                        .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(14.dp))
                        .padding(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Default.Place, null, tint = BrandLight, modifier = Modifier.size(20.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = detailedAddress.ifBlank { "العنوان الدقيق" },
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                            if (commercialZone.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "المنطقة التجارية: $commercialZone",
                                    color = BrandLight,
                                    fontSize = 12.sp
                                )
                            }
                            if (myLocationAddress.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "موقعك: $myLocationAddress",
                                    color = Color(0xFF10B981),
                                    fontSize = 12.sp
                                )
                            }
                        }
                        Text(
                            GeoUtils.formatCoordinates(latitude, longitude),
                            color = Color.White.copy(alpha = 0.5f),
                            fontSize = 10.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color.Black.copy(alpha = 0.6f))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(color))
        Text(label, color = Color.White, fontSize = 11.sp)
    }
}