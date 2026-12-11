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
import androidx.compose.material.icons.automirrored.filled.Chat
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
import com.example.ui.components.LatLng
import com.example.ui.components.LightMapView
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.components.rememberThumbRequest
import com.example.ui.components.formatPrice
import com.example.ui.theme.*
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.state.userErrorString
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProductDetailsScreen(
    shopViewModel: com.example.ui.viewmodel.ShopViewModel = hiltViewModel(),
    ordersViewModel: com.example.ui.viewmodel.OrdersViewModel = hiltViewModel(),
    productId: String,
    onBack: () -> Unit,
    onNavigateToProfile: ((String) -> Unit)? = null,
    onOpenProduct: ((String) -> Unit)? = null,
    onBarcodeClick: ((String) -> Unit)? = null,
    onNavigateToChat: ((String, String, String, String) -> Unit)? = null,
    onNavigateToOrders: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Single-product observation by primary key (was: collect the whole
    // 300-row catalogue in ProductViewModel and find() it here). The
    // ProductViewModel dependency is gone from this screen.
    val localProduct by shopViewModel.observeProductById(productId)
        .collectAsStateWithLifecycle(initialValue = null)
    val favoriteIds by shopViewModel.favoriteProductIds.collectAsStateWithLifecycle()
    val orderSnackbar = remember { SnackbarHostState() }
    var remoteProduct by remember(productId) { mutableStateOf<com.example.data.database.ProductEntity?>(null) }
    var remoteLoading by remember(productId) { mutableStateOf(false) }
    var remoteFailed by remember(productId) { mutableStateOf(false) }
    var retryTick by remember(productId) { mutableIntStateOf(0) }
    // The server copy wins: the locally cached copy can hold the shortened
    // description that the feed endpoint returns, while the detail endpoint
    // returns the complete text.
    val product = remoteProduct ?: localProduct
    val shopRepo = shopViewModel.repository
    val currentUser by shopViewModel.currentUser.collectAsStateWithLifecycle()
    // Unconditional effect keyed on (productId, retryTick): the old
    // `if (!remoteAttempted) LaunchedEffect` composed conditionally, which
    // broke effect identity across recompositions.
    LaunchedEffect(productId, retryTick) {
        remoteLoading = true
        try {
            remoteProduct = shopViewModel.fetchProductById(productId)
            remoteFailed = remoteProduct == null
        } catch (_: Exception) {
            // A network failure is not the same thing as a missing
            // product; the previous code showed "product not found" for
            // both, which sent users to a dead end.
            remoteFailed = true
        } finally {
            remoteLoading = false
        }
    }
    if (product == null) {
        Box(modifier = modifier.fillMaxSize().background(LocalAppColors.current.background), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(AppSpacing.xl)
            ) {
                if (remoteLoading) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    Text("جاري تحميل المنتج...", color = LocalAppColors.current.onSurface)
                } else {
                    Icon(
                        Icons.Default.CloudOff,
                        contentDescription = null,
                        tint = LocalAppColors.current.onSurfaceMuted,
                        modifier = Modifier.size(44.dp)
                    )
                    Text(
                        text = if (remoteFailed) "تعذر تحميل المنتج" else "المنتج غير موجود",
                        color = LocalAppColors.current.onSurface,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (remoteFailed) {
                        Text(
                            "تحقق من اتصالك بالإنترنت وحاول مرة أخرى",
                            color = LocalAppColors.current.onSurfaceMuted,
                            fontSize = 13.sp
                        )
                        PrimaryButton(
                            text = "إعادة المحاولة",
                            onClick = {
                                remoteFailed = false
                                retryTick++
                            },
                            modifier = Modifier.padding(top = AppSpacing.sm)
                        )
                    }
                    SecondaryButton(
                        text = "رجوع",
                        onClick = onBack,
                        modifier = Modifier.padding(top = AppSpacing.xs)
                    )
                }
            }
        }
        return
    }
    val images = remember(product) {
        buildList {
            if (product.logoUri.isNotBlank() && product.logoUri != "default_logo") add(product.logoUri)
            if (product.imagesUris.isNotBlank()) addAll(product.imagesUris.split(","))
        }
            .map { com.example.core.util.MediaUtils.resolveMediaUrl(it.trim()) }
            .filter { it.isNotBlank() }
            .distinct()
    }
    val hasLocation = product.latitude != 0.0 || product.longitude != 0.0
    val whatsappNumber = product.whatsappNumber.ifBlank { product.merchantPhone }
    val hasSocial = whatsappNumber.isNotBlank() || product.facebookLink.isNotBlank() || product.instagramLink.isNotBlank()
    var showMapDialog by remember { mutableStateOf(false) }
    var sharePayload by remember { mutableStateOf<com.example.ui.components.SharePayload?>(null) }
    // The QR sheet used to keep its own `remember` inside a Row scope, which
    // meant the state was owned by a layout node instead of by the screen.
    var showQrSheet by remember { mutableStateOf(false) }
    var orderQuantity by androidx.compose.runtime.saveable.rememberSaveable(productId) { mutableIntStateOf(1) }
    val isFavorite = remember(favoriteIds, productId) { productId in favoriteIds }
    val maxOrderable = remember(product) { product.quantity.coerceAtLeast(1) }
    // The remote copy can replace the local one with a lower stock value: a
    // quantity chosen earlier must never exceed what is still available.
    androidx.compose.runtime.LaunchedEffect(maxOrderable) {
        orderQuantity = orderQuantity.coerceIn(1, maxOrderable)
    }
    val isOutOfStock = product.quantity <= 0
    // QR bitmap hoisted above both conditionals (mini tile + sheet share ONE
    // generation, produced off-main). QrCodeUtils.generateQrBitmap is
    // synchronous CPU work, hence produceState + Dispatchers.Default.
    val qrValue = "https://ghassanstore.ma/product/${product.id}"
    val qrBitmap by produceState<android.graphics.Bitmap?>(initialValue = null, qrValue) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            com.example.core.util.QrCodeUtils.generateQrBitmap(qrValue, 600)
        }
    }
    // Hoisted out of the bottomBar slot (slot-local remembers were recreated
    // whenever the bar's composition restarted).
    var isOrdering by remember { mutableStateOf(false) }
    var isChatting by remember { mutableStateOf(false) }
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
    val activeShare = sharePayload
    if (activeShare != null) {
        com.example.ui.components.ShareSheetModal(
            payload = activeShare,
            onDismiss = { sharePayload = null },
            shopViewModel = shopViewModel
        )
    }
    if (showQrSheet) {
        val qrBitmapLarge = qrBitmap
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("رمز QR", color = LocalAppColors.current.onBackground, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(product.title, color = LocalAppColors.current.onSurfaceMuted, fontSize = 12.sp, maxLines = 1)
                    }
                    IconButton(onClick = { showQrSheet = false }) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق", tint = LocalAppColors.current.onBackground)
                    }
                }
                Box(
                    modifier = Modifier
                        .size(220.dp)
                        .background(Color.White, RoundedCornerShape(16.dp))
                        .padding(12.dp)
                        .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    val large = qrBitmapLarge
                    if (large != null) {
                        androidx.compose.foundation.Image(
                            bitmap = large.asImageBitmap(),
                            contentDescription = "رمز الاستجابة السريعة",
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(Icons.Default.QrCode2, contentDescription = "رمز الاستجابة السريعة", tint = Color.Black, modifier = Modifier.fillMaxSize())
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(LocalAppColors.current.surfaceVariant)
                        .padding(14.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AsyncImage(
                                model = rememberThumbRequest(images.firstOrNull(), 160),
                                contentDescription = null,
                                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)),
                                contentScale = ContentScale.Crop
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(product.title, color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text(
                                    text = remember(product.price, product.currency, product.category) {
                                        "${formatPrice(product.price, product.currency)} • ${product.category}"
                                    },
                                    color = MaterialTheme.colorScheme.primary, fontSize = 12.sp
                                )
                            }
                        }
                        Text(product.description.take(120), color = LocalAppColors.current.onSurfaceMuted, fontSize = 12.sp, lineHeight = 16.sp)
                    }
                }
                PrimaryButton(
                    text = "نسخ الرابط",
                    onClick = {
                        try {
                            val cm = androidx.core.content.ContextCompat.getSystemService(context, android.content.ClipboardManager::class.java)
                            cm?.setPrimaryClip(android.content.ClipData.newPlainText("qr", qrValue))
                            android.widget.Toast.makeText(context, "تم النسخ ✓", android.widget.Toast.LENGTH_SHORT).show()
                        } catch (_: Exception) {}
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
    Scaffold(
        containerColor = LocalAppColors.current.background,
        snackbarHost = { SnackbarHost(orderSnackbar) },
        topBar = {
            TopAppBar(
                title = { Text("تفاصيل المنتج", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = LocalAppColors.current.onSurface) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = LocalAppColors.current.onSurface)
                    }
                },
                actions = {
                    IconButton(onClick = { shopViewModel.toggleFavoriteProduct(productId) }) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            contentDescription = if (isFavorite) "إزالة من المفضلة" else "إضافة إلى المفضلة",
                            tint = if (isFavorite) MaterialTheme.colorScheme.error else LocalAppColors.current.onSurface
                        )
                    }
                    IconButton(
                        onClick = {
                            val shareUrl = "https://ghassanstore.ma/product/${product.id}"
                            val shareText = "${product.title} - ${product.price} ${product.currency}\n\n$shareUrl"
                            sharePayload = com.example.ui.components.SharePayload(
                                title = product.title,
                                shareUrl = shareUrl,
                                shareText = shareText,
                                productShare = com.example.data.websocket.ProductShareDto(
                                    id = product.id,
                                    title = product.title,
                                    price = product.price,
                                    currency = product.currency,
                                    image = images.firstOrNull().orEmpty()
                                )
                            )
                        }
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "مشاركة", tint = LocalAppColors.current.onSurface)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalAppColors.current.background)
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LocalAppColors.current.surfaceVariant)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Quantity selector. The order was hard-coded to a single
                // unit even though the backend supports a quantity and the
                // product carries a stock level, so a buyer could never order
                // more than one item.
                val isOwnProductForBar = currentUser?.id == product.merchantId
                if (isOwnProductForBar) {
                    Text(
                        text = "هذا منتجك — لا يمكنك طلبه أو مراسلة نفسك",
                        color = LocalAppColors.current.onSurfaceMuted,
                        fontSize = 12.sp
                    )
                }
                if (!isOutOfStock) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "الكمية",
                                color = LocalAppColors.current.onSurface,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.width(AppSpacing.sm))
                            Text(
                                text = "(متوفر: $maxOrderable)",
                                color = LocalAppColors.current.onSurfaceMuted,
                                fontSize = 12.sp
                            )
                            Spacer(Modifier.width(AppSpacing.sm))
                            // Line total (unit × quantity), formatted.
                            Text(
                                text = remember(product.price, product.currency, orderQuantity) {
                                    formatPrice(product.price * orderQuantity, product.currency)
                                },
                                color = MaterialTheme.colorScheme.primary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
                            modifier = Modifier
                                .clip(RoundedCornerShape(AppRadius.pill))
                                .background(LocalAppColors.current.surface)
                                .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(AppRadius.pill))
                        ) {
                            IconButton(
                                onClick = { if (orderQuantity > 1) orderQuantity-- },
                                enabled = orderQuantity > 1,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    Icons.Default.Remove,
                                    contentDescription = "إنقاص الكمية",
                                    tint = if (orderQuantity > 1) MaterialTheme.colorScheme.primary else LocalAppColors.current.onSurfaceDim,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                            Text(
                                text = orderQuantity.toString(),
                                color = LocalAppColors.current.onSurface,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.widthIn(min = 22.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            IconButton(
                                onClick = { if (orderQuantity < maxOrderable) orderQuantity++ },
                                enabled = orderQuantity < maxOrderable,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    Icons.Default.Add,
                                    contentDescription = "زيادة الكمية",
                                    tint = if (orderQuantity < maxOrderable) MaterialTheme.colorScheme.primary else LocalAppColors.current.onSurfaceDim,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }
                }
                val isOwnProduct = currentUser?.id == product.merchantId
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                Button(
                    onClick = {
                        if (isOrdering) return@Button
                        isOrdering = true
                        scope.launch {
                            // requireServer=false: offline orders queue as
                            // pending_sync and flush on reconnect instead of
                            // hard-failing (OrdersRepository owns the fallback).
                            val result = ordersViewModel.submitOrder(product, orderQuantity, requireServer = false)
                            isOrdering = false
                            val outcome = result.fold(
                                onSuccess = { "✓ تمت إضافة الطلب" },
                                onFailure = { "تعذر إنشاء الطلب. ${userErrorString(it)}" }
                            )
                            if (result.isSuccess && onNavigateToOrders != null) {
                                val action = orderSnackbar.showSnackbar(
                                    message = outcome,
                                    actionLabel = "عرض الطلبات",
                                    duration = SnackbarDuration.Short
                                )
                                if (action == SnackbarResult.ActionPerformed) {
                                    onNavigateToOrders.invoke()
                                }
                            } else {
                                orderSnackbar.showSnackbar(outcome)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(AppRadius.md),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        disabledContainerColor = LocalAppColors.current.surfaceHigh
                    ),
                    enabled = !isOrdering && !isOutOfStock && !isOwnProduct
                ) {
                    if (isOrdering) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.ShoppingBag, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = when {
                                isOwnProduct -> "منتجك"
                                isOutOfStock -> "نفدت الكمية"
                                else -> "طلب ${orderQuantity.toString()}"
                            },
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                    }
                }
                OutlinedButton(
                        onClick = {
                            if (isChatting || isOwnProduct) return@OutlinedButton
                            isChatting = true
                            scope.launch {
                                try {
                                    val convId = shopRepo.getOrCreateConversation(
                                        product.merchantId, product.merchantName, product.logoUri
                                    )
                                    if (convId != null && onNavigateToChat != null) {
                                        onNavigateToChat(convId, product.merchantId, product.merchantName, product.logoUri)
                                    } else if (onNavigateToChat == null) {
                                        android.widget.Toast.makeText(context, "جاري فتح المحادثة...", android.widget.Toast.LENGTH_SHORT).show()
                                    } else {
                                        android.widget.Toast.makeText(context, "تعذر إنشاء المحادثة — حاول مرة أخرى", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                } catch (e: Exception) {
                                    android.widget.Toast.makeText(context, userErrorString(e, "تعذر إنشاء المحادثة، حاول مرة أخرى"), android.widget.Toast.LENGTH_SHORT).show()
                                } finally {
                                    isChatting = false
                                }
                            }
                        },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(AppRadius.md),
                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                        enabled = !isChatting && !isOwnProduct
                    ) {
                        if (isChatting) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = MaterialTheme.colorScheme.primary, strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (isOwnProduct) "منتجك" else "تواصل مع البائع", fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
                    }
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
            // A product without any image produced a HorizontalPager with
            // pageCount = 0, which throws. The pager is therefore only
            // created when there is at least one image; otherwise a themed
            // placeholder is shown.
            val pagerState = rememberPagerState(pageCount = { images.size.coerceAtLeast(1) })
            Box(modifier = Modifier.fillMaxWidth().height(300.dp)) {
                if (images.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        LocalAppColors.current.surfaceVariant,
                                        LocalAppColors.current.surface
                                    )
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                        ) {
                            Icon(
                                Icons.Default.ImageNotSupported,
                                contentDescription = null,
                                tint = LocalAppColors.current.onSurfaceMuted,
                                modifier = Modifier.size(40.dp)
                            )
                            Text(
                                "لا توجد صور لهذا المنتج",
                                color = LocalAppColors.current.onSurfaceMuted,
                                fontSize = 13.sp
                            )
                        }
                    }
                } else {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize()
                ) { page ->
                    AsyncImage(
                        model = rememberThumbRequest(images[page], 1080),
                        contentDescription = "صورة المنتج",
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
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                    ) {
                        // In an RTL layout "previous" is the item on the right,
                        // so the auto-mirrored left arrow is the correct one.
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "الصورة السابقة", tint = Color.White)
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
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "الصورة التالية", tint = Color.White)
                    }
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(12.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = Color.Black.copy(alpha = 0.6f)
                    ) {
                        Text(
                            text = "${pagerState.currentPage + 1} / ${images.size}",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
            }
            if (images.size > 1) {
                androidx.compose.foundation.lazy.LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(images.size) { index ->
                        val selected = pagerState.currentPage == index
                        AsyncImage(
                            model = rememberThumbRequest(images[index], 160),
                            contentDescription = "صورة مصغرة ${index + 1}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(58.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    width = if (selected) 2.dp else 1.dp,
                                    color = if (selected) MaterialTheme.colorScheme.primary else LocalAppColors.current.border,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable {
                                    scope.launch { pagerState.animateScrollToPage(index) }
                                }
                        )
                    }
                }
            }
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = product.title,
                        color = LocalAppColors.current.onBackground,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = remember(product.price, product.currency) {
                            formatPrice(product.price, product.currency)
                        },
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(AppRadius.sm))
                            .padding(horizontal = AppSpacing.md, vertical = AppSpacing.xs)
                    ) {
                        Text(
                            text = product.category,
                            color = MaterialTheme.colorScheme.primary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    // rating 0 means "unrated" (backend default since
                    // migration 52) — never render a fabricated 0.0 score.
                    if (product.rating > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Star,
                            contentDescription = "التقييم",
                            tint = LocalAppColors.current.warning,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                        Text(
                            text = String.format("%.1f", product.rating),
                            color = LocalAppColors.current.warning,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    // Stock state is part of the buyer's decision, but it was
                    // only revealed in the bottom bar after the product had
                    // already been read.
                    if (!isOutOfStock) {
                        Box(
                            modifier = Modifier
                                .background(
                                    if (maxOrderable <= 3) LocalAppColors.current.warning.copy(alpha = 0.18f)
                                    else LocalAppColors.current.success.copy(alpha = 0.18f),
                                    RoundedCornerShape(AppRadius.sm)
                                )
                                .padding(horizontal = AppSpacing.sm, vertical = AppSpacing.xs)
                        ) {
                            Text(
                                text = if (maxOrderable <= 3) "آخر $maxOrderable قطع" else "متوفر: $maxOrderable",
                                color = if (maxOrderable <= 3) LocalAppColors.current.warning else LocalAppColors.current.success,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.error.copy(alpha = 0.16f), RoundedCornerShape(AppRadius.sm))
                                .padding(horizontal = AppSpacing.sm, vertical = AppSpacing.xs)
                        ) {
                            Text(
                                text = "نفدت الكمية",
                                color = MaterialTheme.colorScheme.error,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                DetailSectionTitle("الوصف")
                Text(
                    text = product.description.ifEmpty { "لا يوجد وصف لهذا المنتج." },
                    color = LocalAppColors.current.onSurfaceMuted,
                    fontSize = 14.sp,
                    lineHeight = 22.sp
                )
                if (hasLocation) {
                    DetailSectionTitle("الموقع ورمز QR")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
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
                                    Icon(Icons.Default.LocationOn, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = product.address.ifBlank { "عرض الموقع" },
                                            color = LocalAppColors.current.onBackground,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                        if (product.commercialZone.isNotBlank()) {
                                            Text(
                                                text = product.commercialZone,
                                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.9f),
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(AppRadius.md))
                                .background(LocalAppColors.current.surfaceVariant)
                                .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(AppRadius.md))
                                .clickable { showQrSheet = true }
                                .padding(12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                // Real mini QR (hoisted bitmap above); the
                                // generic icon was a dishonest placeholder
                                // that looked scannable but was not.
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .background(Color.White, RoundedCornerShape(10.dp))
                                        .padding(4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val miniQr = qrBitmap
                                    if (miniQr != null) {
                                        androidx.compose.foundation.Image(
                                            bitmap = miniQr.asImageBitmap(),
                                            contentDescription = "رمز الاستجابة السريعة للمنتج",
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Icon(
                                            Icons.Default.QrCode2,
                                            contentDescription = null,
                                            tint = Color.Black,
                                            modifier = Modifier.fillMaxSize().padding(8.dp)
                                        )
                                    }
                                }
                                Text(product.title.take(12), color = LocalAppColors.current.onBackground, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                Box(modifier = Modifier.background(MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp)) {
                                    Text("عرض الرمز", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
                if (product.barcodeImageUri.isNotBlank()) {
                    DetailSectionTitle("باركود المنتج")
                    Text("QR مربع أو باركود مخطط — اضغط على الصورة لعرضها بحجم كبير", color = LocalAppColors.current.onSurfaceMuted, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White)
                            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.2f), RoundedCornerShape(16.dp))
                            .clickable { onBarcodeClick?.invoke(product.id) }
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            model = rememberThumbRequest(product.barcodeImageUri, 720),
                            contentDescription = "الباركود",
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
                // Validate contact targets AT DISPLAY: an invalid saved link
                // hides its chip entirely instead of rendering a tappable
                // chip whose tap silently does nothing.
                val validWhatsapp = remember(whatsappNumber) {
                    whatsappNumber.filter { it.isDigit() }.length >= 7
                }
                val validFacebook = remember(product.facebookLink) {
                    try {
                        val uri = Uri.parse(product.facebookLink)
                        val host = uri.host?.lowercase()
                        uri.scheme == "https" && host != null &&
                            (host == "facebook.com" || host.endsWith(".facebook.com"))
                    } catch (_: Exception) { false }
                }
                val validInstagram = remember(product.instagramLink) {
                    try {
                        val uri = Uri.parse(product.instagramLink)
                        val host = uri.host?.lowercase()
                        uri.scheme == "https" && host != null &&
                            (host == "instagram.com" || host.endsWith(".instagram.com"))
                    } catch (_: Exception) { false }
                }
                if (validWhatsapp || validFacebook || validInstagram) {
                    DetailSectionTitle("تواصل مع البائع")
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (validWhatsapp) {
                            ContactChip(
                                modifier = Modifier.weight(1f),
                                label = "واتساب",
                                sub = whatsappNumber,
                                icon = Icons.AutoMirrored.Filled.Chat,
                                color = MaterialTheme.colorScheme.primary,
                                onClick = {
                                    try {
                                        // Merchant-controlled value: digits only, so it
                                        // cannot inject extra query params (&text=…).
                                        val digits = whatsappNumber.filter { it.isDigit() }
                                        if (digits.isNotBlank()) {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=$digits")))
                                        }
                                    } catch (_: Exception) {}
                                }
                            )
                        }
                        if (validFacebook) {
                            ContactChip(
                                modifier = Modifier.weight(1f),
                                label = "فيسبوك",
                                sub = "الصفحة الرسمية",
                                icon = Icons.Default.ThumbUp,
                                color = MaterialTheme.colorScheme.primary,
                                onClick = {
                                    try {
                                        // Merchant-controlled link: https + facebook host only.
                                        val uri = Uri.parse(product.facebookLink)
                                        val host = uri.host?.lowercase()
                                        if (uri.scheme == "https" && host != null &&
                                            (host == "facebook.com" || host.endsWith(".facebook.com"))
                                        ) {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                                        }
                                    } catch (_: Exception) {}
                                }
                            )
                        }
                        if (validInstagram) {
                            ContactChip(
                                modifier = Modifier.weight(1f),
                                label = "انستغرام",
                                sub = "الحساب الرسمي",
                                icon = Icons.Default.CameraAlt,
                                color = MaterialTheme.colorScheme.primary,
                                onClick = {
                                    try {
                                        // Merchant-controlled link: https + instagram host only.
                                        val uri = Uri.parse(product.instagramLink)
                                        val host = uri.host?.lowercase()
                                        if (uri.scheme == "https" && host != null &&
                                            (host == "instagram.com" || host.endsWith(".instagram.com"))
                                        ) {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                                        }
                                    } catch (_: Exception) {}
                                }
                            )
                        }
                    }
                }
                DetailSectionTitle(
                    title = "البائع",
                    action = {
                        TextButton(onClick = { onNavigateToProfile?.invoke(product.merchantId) }) {
                            Text(
                                "استكشاف المزيد",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                )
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
                    // Explicit avatar handling: blank/"default_logo" shows the
                    // initial tile instead of requesting a bogus "default"
                    // URL; real values go through resolveMediaUrl.
                    val sellerAvatarUrl = remember(product.logoUri) {
                        com.example.core.util.MediaUtils.resolveMediaUrl(
                            product.logoUri.takeIf { it.isNotBlank() && it != "default_logo" && it != "default" }.orEmpty()
                        )
                    }
                    if (sellerAvatarUrl.isNotBlank()) {
                        AsyncImage(
                            model = rememberThumbRequest(sellerAvatarUrl, 160),
                            contentDescription = "الصورة الشخصية",
                            modifier = Modifier.size(48.dp).clip(CircleShape).border(1.dp, MaterialTheme.colorScheme.primary, CircleShape),
                            contentScale = ContentScale.Crop,
                            placeholder = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder),
                            error = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer)
                                .border(1.dp, MaterialTheme.colorScheme.primary, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = product.merchantName.take(1).uppercase().ifBlank { "؟" },
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp
                            )
                        }
                    }
                    Column {
                        Text(
                            text = product.merchantName,
                            color = LocalAppColors.current.onBackground,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            // The previous label claimed every merchant was a
                            // "certified seller" regardless of the actual
                            // verification state.
                            text = "بائع على Ghassanstore",
                            color = MaterialTheme.colorScheme.primary,
                            fontSize = 12.sp
                        )
                    }
                }
                Spacer(modifier = Modifier.height(60.dp))
            }
        }
    }
}
/** One consistent section header for the product detail page. */
@Composable
private fun DetailSectionTitle(
    title: String,
    action: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = AppSpacing.xl, bottom = AppSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
    ) {
        Box(
            modifier = Modifier
                .size(width = 3.dp, height = 18.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.primary)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = LocalAppColors.current.onBackground,
            modifier = Modifier.weight(1f)
        )
        action?.invoke()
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
        Text(label, color = LocalAppColors.current.onBackground, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(sub, color = LocalAppColors.current.onSurfaceMuted, fontSize = 10.sp, maxLines = 1)
    }
}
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
    val productPoint = remember(latitude, longitude) { LatLng(latitude, longitude) }
    var myLocation by remember { mutableStateOf<LatLng?>(null) }
    var myLocationAddress by remember { mutableStateOf("") }
    var detailedAddress by remember { mutableStateOf(savedAddress) }
    var isLocating by remember { mutableStateOf(false) }
    var hasLocationPermission by remember {
        mutableStateOf(GeoUtils.hasLocationPermission(context))
    }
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
                val gp = LatLng(loc.latitude, loc.longitude)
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
                    Icon(Icons.Default.LocationOn, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "موقع المنتج",
                            color = LocalAppColors.current.onBackground,
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp
                        )
                        Text(
                            productTitle,
                            color = LocalAppColors.current.onSurfaceMuted,
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text("إغلاق", color = MaterialTheme.colorScheme.primary)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(16.dp))
                ) {
                    LightMapView(
                        center = productPoint,
                        markers = buildList {
                            add(productPoint)
                            myLocation?.let { add(it) }
                        },
                        enabled = false
                    )
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LegendDot(MaterialTheme.colorScheme.primary, "موقع المنتج")
                        if (myLocation != null) LegendDot(LocalAppColors.current.success, "موقعك الحالي")
                    }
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
                        containerColor = LocalAppColors.current.success,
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
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(LocalAppColors.current.surface)
                        .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(14.dp))
                        .padding(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Default.Place, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = detailedAddress.ifBlank { "العنوان الدقيق" },
                                color = LocalAppColors.current.onBackground,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                            if (commercialZone.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "المنطقة التجارية: $commercialZone",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 12.sp
                                )
                            }
                            if (myLocationAddress.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "موقعك: $myLocationAddress",
                                    color = LocalAppColors.current.success,
                                    fontSize = 12.sp
                                )
                            }
                        }
                        Text(
                            GeoUtils.formatCoordinates(latitude, longitude),
                            color = LocalAppColors.current.onSurfaceMuted,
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
