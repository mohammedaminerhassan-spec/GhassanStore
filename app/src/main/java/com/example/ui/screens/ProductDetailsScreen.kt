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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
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
import coil3.compose.AsyncImage
import com.example.core.util.GeoUtils
import com.example.ui.components.AppRadius
import com.example.ui.components.AppSpacing
import com.example.ui.components.OsmMapView
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.theme.*
import com.example.ui.viewmodel.ProductViewModel
import androidx.hilt.navigation.compose.hiltViewModel
import org.osmdroid.util.GeoPoint
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.asImageBitmap

import androidx.lifecycle.compose.collectAsStateWithLifecycle
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProductDetailsScreen(
    productViewModel: ProductViewModel = hiltViewModel(),
    productId: String,
    onBack: () -> Unit,
    onNavigateToProfile: ((String) -> Unit)? = null,
    onOpenProduct: ((String) -> Unit)? = null,
    onBarcodeClick: ((String) -> Unit)? = null,
    onNavigateToChat: ((String, String, String, String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val products by productViewModel.products.collectAsStateWithLifecycle()
    // Deep-link / QR fallback: the local projection may not contain this id
    // yet — fetch it once from the server (persisted to Room on success).
    var remoteProduct by remember(productId) { mutableStateOf<com.example.data.database.ProductEntity?>(null) }
    var remoteLoading by remember(productId) { mutableStateOf(false) }
    var remoteAttempted by remember(productId) { mutableStateOf(false) }
    val product = products.find { it.id == productId } ?: remoteProduct

    if (product == null && !remoteAttempted) {
        LaunchedEffect(productId) {
            remoteLoading = true
            try {
                remoteProduct = productViewModel.fetchProductById(productId)
            } finally {
                remoteLoading = false
                remoteAttempted = true
            }
        }
    }

    if (product == null) {
        Box(modifier = modifier.fillMaxSize().background(LocalAppColors.current.background), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (remoteLoading) {
                    CircularProgressIndicator(color = BrandLight)
                    Text("جاري تحميل المنتج...", color = LocalAppColors.current.onSurface)
                } else {
                    Text("المنتج غير موجود", color = LocalAppColors.current.onSurface)
                    Button(onClick = onBack) { Text("رجوع") }
                }
            }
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
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalAppColors.current.background)
            )
        },
        bottomBar = {
            // Senior fix: 7yedna Whatsapp — daba 2 zir: Talab+ w Tawasol → chat s7i7 bla glitch
            val ordersViewModel: com.example.ui.viewmodel.OrdersViewModel = hiltViewModel()
            val ordersRepo = ordersViewModel.repository
            val shopViewModel: com.example.ui.viewmodel.ShopViewModel = hiltViewModel()
            val shopRepo = shopViewModel.repository
            var isOrdering by remember { mutableStateOf(false) }
            var isChatting by remember { mutableStateOf(false) }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LocalAppColors.current.surfaceVariant)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Zir Talab + — y7t f l'ordre (local + server)
                Button(
                    onClick = {
                        if (isOrdering) return@Button
                        isOrdering = true
                        try {
                            ordersRepo.addOrder(product, 1)
                            android.widget.Toast.makeText(context, "✓ تمت إضافة الطلب", android.widget.Toast.LENGTH_SHORT).show()
                        } catch (_: Exception) {}
                        isOrdering = false
                    },
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BrandLight),
                    enabled = !isOrdering
                ) {
                    if (isOrdering) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.ShoppingBag, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("طلب +", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
                // Zir Tawasol — ydi l mohadatha, hariss ila server ma3qol
                OutlinedButton(
                    onClick = {
                        if (isChatting) return@OutlinedButton
                        isChatting = true
                        scope.launch {
                            try {
                                // Hariss: ycrea mohadatha f server, ila server tay7 ydir local fallback bla glitch
                                val convId = shopRepo.getOrCreateConversation(
                                    product.merchantId, product.merchantName, product.logoUri
                                )
                                if (convId != null && onNavigateToChat != null) {
                                    onNavigateToChat(convId, product.merchantId, product.merchantName, product.logoUri)
                                } else if (onNavigateToChat == null) {
                                    // fallback: open chat via productViewModel? just toast
                                    android.widget.Toast.makeText(context, "جاري فتح المحادثة...", android.widget.Toast.LENGTH_SHORT).show()
                                } else {
                                    android.widget.Toast.makeText(context, "تعذر إنشاء المحادثة — حاول مرة أخرى", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            } catch (e: Exception) {
                                android.widget.Toast.makeText(context, "خطأ: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
                            } finally {
                                isChatting = false
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BrandLight),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BrandLight),
                    enabled = !isChatting
                ) {
                    if (isChatting) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = BrandLight, strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Chat, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("تواصل", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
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

                if (images.size > 1) {
                    IconButton(
                        onClick = {
                            scope.launch {
                                val prev = if (pagerState.currentPage > 0) pagerState.currentPage - 1 else images.size - 1
                                pagerState.animateScrollToPage(prev)
                            }
                        },
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 8.dp)
                            .size(36.dp)
                            .background(Color.Black.copy(alpha = 0.4f), CircleShape)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "السابق", tint = Color.White)
                    }

                    IconButton(
                        onClick = {
                            scope.launch {
                                val next = if (pagerState.currentPage < images.size - 1) pagerState.currentPage + 1 else 0
                                pagerState.animateScrollToPage(next)
                            }
                        },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 8.dp)
                            .size(36.dp)
                            .background(Color.Black.copy(alpha = 0.4f), CircleShape)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "التالي", tint = Color.White)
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

                Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .background(Brand.copy(alpha = 0.2f), RoundedCornerShape(AppRadius.sm))
                            .padding(horizontal = AppSpacing.md, vertical = AppSpacing.xs)
                    ) {
                        Text(
                            text = product.category,
                            color = BrandLight,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Star, contentDescription = "التقييم", tint = Warning, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(2.dp))
                        Text(
                            text = String.format("%.1f", product.rating),
                            color = Warning,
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
                    Text("الموقع الجغرافي ورمز QR", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Map Section
                        Box(
                            modifier = Modifier
                                .weight(1.5f)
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
                                            text = product.address.ifBlank { "عرض الموقع" },
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                        if (product.commercialZone.isNotBlank()) {
                                            Text(
                                                text = product.commercialZone,
                                                color = BrandLight.copy(alpha = 0.9f),
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // QR Section - senior fix: generate off main thread (was blocking composition)
                        var showQrSheet by remember { mutableStateOf(false) }
                        val qrValue = "https://ghassanstore.ma/product/${product.id}"
                        var qrThumb by remember(qrValue) { mutableStateOf<android.graphics.Bitmap?>(null) }
                        LaunchedEffect(qrValue) {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                qrThumb = com.example.core.util.QrCodeUtils.generateQrBitmap(qrValue, 300)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Brush.linearGradient(listOf(BrandLight.copy(alpha=0.15f), LocalAppColors.current.surface)))
                                .border(1.dp, BrandLight.copy(alpha=0.4f), RoundedCornerShape(16.dp))
                                .clickable { showQrSheet = true }
                                .padding(12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(modifier = Modifier.size(56.dp).background(Color.White, RoundedCornerShape(10.dp)).padding(4.dp)) {
                                    val thumb = qrThumb
                                    if (thumb != null) {
                                        androidx.compose.foundation.Image(bitmap = thumb.asImageBitmap(), contentDescription = "QR", modifier = Modifier.fillMaxSize())
                                    } else {
                                        Icon(Icons.Default.QrCode2, contentDescription = "QR Code", tint = Color.Black, modifier = Modifier.fillMaxSize().padding(8.dp))
                                    }
                                }
                                Text(product.title.take(12), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                Box(modifier = Modifier.background(BrandLight, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp)) {
                                    Text("قراءة", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        
                        if (showQrSheet) {
                            ModalBottomSheet(
                                onDismissRequest = { showQrSheet = false },
                                containerColor = LocalAppColors.current.surface,
                                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Column {
                                            Text("رمز QR", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                            Text(product.title, color = Color.White.copy(alpha=0.7f), fontSize = 12.sp, maxLines = 1)
                                        }
                                        IconButton(onClick = { showQrSheet = false }) {
                                            Icon(Icons.Default.Close, contentDescription = "إغلاق", tint = Color.White)
                                        }
                                    }
                                    var qrBitmapLarge by remember(qrValue) { mutableStateOf<android.graphics.Bitmap?>(null) }
                                    LaunchedEffect(qrValue) {
                                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                            qrBitmapLarge = com.example.core.util.QrCodeUtils.generateQrBitmap(qrValue, 600)
                                        }
                                    }
                                    Box(
                                        modifier = Modifier.size(220.dp).background(Color.White, RoundedCornerShape(16.dp)).padding(12.dp).border(2.dp, BrandLight, RoundedCornerShape(16.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        val large = qrBitmapLarge
                                        if (large != null) {
                                            androidx.compose.foundation.Image(
                                                bitmap = large.asImageBitmap(),
                                                contentDescription = "QR",
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        } else {
                                            Icon(Icons.Default.QrCode2, contentDescription = "QR", tint = Color.Black, modifier = Modifier.fillMaxSize())
                                        }
                                    }
                                    // Info card - ihtirafi
                                    Box(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(LocalAppColors.current.surfaceVariant).padding(14.dp)) {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                AsyncImage(model = images.firstOrNull(), contentDescription = null, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(product.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                                    Text("${product.price} ${product.currency} • ${product.category}", color = BrandLight, fontSize = 12.sp)
                                                }
                                            }
                                            Text(product.description.take(120), color = Color.White.copy(alpha=0.8f), fontSize = 12.sp, lineHeight = 16.sp)
                                        }
                                    }
                                    PrimaryButton(text = "نسخ الرابط", onClick = { try{ val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager; cm.setPrimaryClip(android.content.ClipData.newPlainText("qr", qrValue)); android.widget.Toast.makeText(context, "تم النسخ ✓", android.widget.Toast.LENGTH_SHORT).show() }catch(_:Exception){} }, modifier = Modifier.fillMaxWidth())
                                    Spacer(modifier = Modifier.height(8.dp))
                                }
                            }
                        }
                    }
                }

                // ── Barcode tswira — hya li katban f Home, clickable → wajihat tswira + zir scan ta7t ──
                if (product.barcodeImageUri.isNotBlank()) {
                    Spacer(modifier = Modifier.height(24.dp))
                    Text("باركود المنتج الحقيقي", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("QR مربع أو باركود مخطط — اضغط على الصورة لعرضها بحجم كبير", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White)
                            .border(1.dp, BrandLight.copy(alpha = 0.2f), RoundedCornerShape(16.dp))
                            .clickable { onBarcodeClick?.invoke(product.id) }
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            model = product.barcodeImageUri,
                            contentDescription = "Barcode",
                            modifier = Modifier.fillMaxWidth().heightIn(min = 110.dp, max = 180.dp),
                            contentScale = ContentScale.Fit
                        )
                    }
                    if (product.barcodeValue.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "${product.barcodeValue} • ${product.barcodeType.ifBlank { "CODE" }}",
                            color = LocalAppColors.current.onSurfaceMuted,
                            fontSize = 11.sp,
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        )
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("البائع", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { onNavigateToProfile?.invoke(product.merchantId) }) {
                        Text("استكشاف المزيد", color = BrandLight, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(LocalAppColors.current.surface)
                        .clickable { onNavigateToProfile?.invoke(product.merchantId) }
                        .padding(16.dp)
                ) {
                    AsyncImage(
                        model = product.logoUri.ifBlank { "default" },
                        contentDescription = "Avatar",
                        modifier = Modifier.size(48.dp).clip(CircleShape).border(1.dp, BrandLight, CircleShape),
                        contentScale = ContentScale.Crop
                    )
                    Column {
                        Text(
                            text = product.merchantName,
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "بائع معتمد",
                            color = BrandLight,
                            fontSize = 12.sp
                        )
                    }
                }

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