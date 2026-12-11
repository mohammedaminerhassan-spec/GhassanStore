package com.example.ui.screens
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.ui.theme.*
import com.example.ui.components.PrimaryButton
import com.example.ui.components.formatPrice
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.example.ui.viewmodel.ProductViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
@OptIn(ExperimentalMaterial3Api::class)
@Suppress("DEPRECATION") // LocalClipboardManager still functional; see AiChatScreen note.
@Composable
fun BarcodeDetailScreen(
    productId: String,
    productViewModel: ProductViewModel = hiltViewModel(),
    onBack: () -> Unit,
    onOpenProduct: (String) -> Unit = {}
) {
    val products by productViewModel.products.collectAsStateWithLifecycle()
    // The list is a bounded snapshot, so a product that is not in it is not
    // necessarily missing: fetch it from the server before giving up.
    var fetched by remember(productId) { mutableStateOf<com.example.data.database.ProductEntity?>(null) }
    var loading by remember(productId) { mutableStateOf(true) }
    var retryKey by remember(productId) { mutableIntStateOf(0) }
    LaunchedEffect(productId, retryKey) {
        loading = true
        if (products.none { it.id == productId }) {
            fetched = try { productViewModel.fetchProductById(productId) } catch (_: Exception) { null }
        }
        loading = false
    }
    val product = products.find { it.id == productId } ?: fetched
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current
    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            TopAppBar(
                title = { Text("تفاصيل المنتج", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = LocalAppColors.current.onBackground) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = LocalAppColors.current.onBackground)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalAppColors.current.background)
            )
        }
    ) { innerPadding ->
        if (product == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(innerPadding).padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                if (loading) {
                    CircularProgressIndicator(color = BrandLight)
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text("تعذر تحميل المنتج", color = LocalAppColors.current.onBackground)
                        PrimaryButton(
                            text = "إعادة المحاولة",
                            onClick = { retryKey++ },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
            return@Scaffold
        }
        val barcodeImage = product.barcodeImageUri.ifBlank { product.logoUri }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .shadow(12.dp, RoundedCornerShape(20.dp), spotColor = BrandLight.copy(alpha = 0.25f))
                    .background(Color.White)
                    .border(1.dp, Color(0xFFE5E7EB), RoundedCornerShape(20.dp))
                    .padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                if (barcodeImage.isNotBlank() && barcodeImage != "default_logo") {
                    AsyncImage(
                        model = barcodeImage,
                        contentDescription = "الباركود",
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 320.dp),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Text("لا توجد صورة باركود", color = Color.Gray)
                }
            }
            PrimaryButton(
                text = if (showInfo) "إخفاء البيانات" else "عرض بيانات المنتج",
                icon = Icons.Default.QrCodeScanner,
                onClick = { showInfo = !showInfo },
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = { onOpenProduct(product.id) },
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(16.dp)
                ) { Text("فتح المنتج") }
                if (product.barcodeValue.isNotBlank()) {
                    OutlinedButton(
                        onClick = { clipboardManager.setText(AnnotatedString(product.barcodeValue)) },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) { Text("نسخ الباركود") }
                }
            }
            AnimatedVisibility(
                visible = showInfo,
                enter = fadeIn() + expandVertically()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(LocalAppColors.current.surface)
                        .border(1.dp, BrandLight.copy(alpha = 0.15f), RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Verified, contentDescription = null, tint = Success, modifier = Modifier.size(18.dp))
                        Text("بيانات المنتج الحقيقي", color = BrandLight, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                    HorizontalDivider(color = LocalAppColors.current.border.copy(alpha = 0.3f))
                    InfoRow("الاسم", product.title)
                    InfoRow("السعر", formatPrice(product.price, product.currency))
                    InfoRow("الفئة", product.category)
                    InfoRow("الكمية", "${product.quantity}")
                    if (product.barcodeValue.isNotBlank()) {
                        InfoRow("الباركود", product.barcodeValue)
                        // Only show the type when the server recorded one;
                        // guessing CODE_128 for every numeric code mislabels
                        // EAN/UPC barcodes.
                        InfoRow("النوع", product.barcodeType.ifBlank { "غير محدد" })
                    }
                    if (product.description.isNotBlank()) {
                        Text(product.description, color = LocalAppColors.current.onSurface, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                    Text(
                        // Plain product view — no scanning happened here, so
                        // do not claim a successful scan or verification.
                        "بيانات المنتج كما أدخلها البائع",
                        color = Success,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().background(Success.copy(alpha = 0.12f), RoundedCornerShape(8.dp)).padding(8.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}
@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = LocalAppColors.current.onSurfaceMuted, fontSize = 12.sp)
        Text(value, color = LocalAppColors.current.onBackground, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End, modifier = Modifier.weight(1f).padding(start = 12.dp))
    }
}
