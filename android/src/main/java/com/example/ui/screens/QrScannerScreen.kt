package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import coil3.compose.AsyncImage
import com.example.data.database.MerchantEntity
import com.example.data.database.ProductEntity
import com.example.ui.components.PrimaryButton
import com.example.ui.components.OsmMapView
import com.example.ui.components.AppRadius
import com.example.ui.theme.BrandLight
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.Success
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import org.osmdroid.util.GeoPoint
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * QR / barcode scanner.
 * Scans a product QR code (camera) or an image picked from the gallery,
 * then shows the found product in a nice card. "عرض المنتج" opens it organized.
 * Also scans user QR codes (ghassanstore://user/{id}): following them instantly
 * and showing their shop location on the map.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrScannerScreen(
    products: List<ProductEntity>,
    merchants: List<MerchantEntity> = emptyList(),
    currentUserId: String = "",
    followingIds: Set<String> = emptySet(),
    onFollowToggle: (String) -> Unit = {},
    onBack: () -> Unit,
    onOpenProduct: (String) -> Unit,
    onOpenMerchant: (String) -> Unit = {},
    onQrCaptured: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var scanMessage by remember { mutableStateOf("حرّك الهاتف لتوجيه الكاميرا نحو رمز QR") }
    var detectedRaw by remember { mutableStateOf<String?>(null) }
    var galleryError by remember { mutableStateOf<String?>(null) }
    val scanLock = remember { AtomicBoolean(false) }

    // ── CameraX setup ───────────────────────────────────────
    val previewView = remember { PreviewView(context) }
    val scannerRef = remember { mutableStateOf<BarcodeScanner?>(null) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    // Owned analysis executor — shut down in onDispose (thread-leak fix).
    val analysisExecutorRef = remember { mutableStateOf<java.util.concurrent.ExecutorService?>(null) }

    // bip + animation — khfif
    val toneGen = remember { try { android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 80) } catch (_: Exception) { null } }
    DisposableEffect(Unit) { onDispose { try { toneGen?.release() } catch (_: Exception) {} } }
    fun playBip() {
        try {
            toneGen?.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 120)
            // haptic khfif
            val vibrator = try { context.getSystemService(android.content.Context.VIBRATOR_SERVICE) as? android.os.Vibrator } catch (_: Exception) { null }
            try { vibrator?.vibrate(android.os.VibrationEffect.createOneShot(60, android.os.VibrationEffect.DEFAULT_AMPLITUDE)) } catch (_: Exception) { vibrator?.vibrate(60) }
        } catch (_: Exception) {}
    }
    val handleRaw: (String) -> Unit = { raw ->
        if (scanLock.compareAndSet(false, true)) {
            playBip()
            if (onQrCaptured != null) {
                onQrCaptured(raw)
            } else {
                detectedRaw = raw
            }
        }
    }

    fun decodeInputImage(input: InputImage) {
        val scanner = scannerRef.value ?: BarcodeScanning.getClient().also { scannerRef.value = it }
        scanner.process(input)
            .addOnSuccessListener { barcodes ->
                val text = barcodes.firstOrNull()?.rawValue
                if (text != null) handleRaw(text)
            }
            .addOnFailureListener { e -> Log.w("QrScanner", "Scan failed: ${e.message}") }
    }

    LaunchedEffect(hasCameraPermission) {
        if (!hasCameraPermission) return@LaunchedEffect
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            val provider = providerFuture.get()
            cameraProviderRef = provider
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            val scanner = BarcodeScanning.getClient(
                BarcodeScannerOptions.Builder()
                    .setBarcodeFormats(
                        Barcode.FORMAT_QR_CODE,
                        Barcode.FORMAT_CODE_128, Barcode.FORMAT_CODE_39,
                        Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E,
                        Barcode.FORMAT_CODABAR, Barcode.FORMAT_CODE_93
                    )
                    .build()
            )
            scannerRef.value = scanner
            val frameCounter = java.util.concurrent.atomic.AtomicInteger(0)
            val executor = Executors.newSingleThreadExecutor()
            // Root-cause fix: executor was created per bind and never shut down —
            // every visit leaked a thread. Track and shut it down in onDispose.
            analysisExecutorRef.value?.let { old ->
                try { old.shutdownNow() } catch (_: Exception) {}
            }
            analysisExecutorRef.value = executor
            analysis.setAnalyzer(executor) { imageProxy ->
                // Battery: stop scanning once a code was found, and only
                // analyze 1 frame out of 2 to cut CPU/MLKit load (was 1/3 too slow - camera wa9fa)
                if (scanLock.get()) {
                    imageProxy.close()
                    return@setAnalyzer
                }
                if (frameCounter.incrementAndGet() % 2 != 0) {
                    imageProxy.close()
                    return@setAnalyzer
                }
                val mediaImage = imageProxy.image
                if (mediaImage == null) {
                    imageProxy.close()
                    return@setAnalyzer
                }
                val input = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                scanner.process(input)
                    .addOnSuccessListener { barcodes ->
                        val text = barcodes.firstOrNull()?.rawValue
                        if (text != null) handleRaw(text)
                    }
                    .addOnFailureListener { imageProxy.close() }
                    .addOnCompleteListener { try{ imageProxy.close() } catch(_:Exception){} }
            }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (e: Exception) {
                Log.e("QrScanner", "bindToLifecycle failed: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    DisposableEffect(Unit) {
        onDispose {
            scannerRef.value?.close()
            scannerRef.value = null
            try { cameraProviderRef?.unbindAll() } catch (_: Exception) {}
            cameraProviderRef = null
            analysisExecutorRef.value?.let { ex ->
                try { ex.shutdownNow() } catch (_: Exception) {}
            }
            analysisExecutorRef.value = null
        }
    }

    // ── Permission launcher ─────────────────────────────────
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (!granted) scanMessage = "إذن الكاميرا مطلوب لمسح الرموز"
    }

    // ── Gallery picker ──────────────────────────────────────
    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        galleryError = null
        try {
            val scanner = scannerRef.value ?: BarcodeScanning.getClient().also { scannerRef.value = it }
            decodeInputImage(InputImage.fromFilePath(context, uri))
        } catch (e: Exception) {
            galleryError = "تعذر قراءة الصورة"
            Log.e("QrScanner", "Gallery decode failed: ${e.message}", e)
        }
    }

    // ── Parse result → product / user ──────────────────────────────
    val parsedProduct = remember(detectedRaw, products) {
        val raw = detectedRaw ?: return@remember null
        val id = parseProductId(raw)
        if (id != null) products.find { it.id == id } else null
    }
    val parsedUserId = remember(detectedRaw) {
        val raw = detectedRaw ?: return@remember null
        com.example.core.util.QrCodeUtils.parseUserQrValue(raw)
    }
    val parsedUser = remember(parsedUserId, merchants) {
        val id = parsedUserId ?: return@remember null
        merchants.find { it.id == id }
    }
    // The scanned user's shop location (from their products), else Casablanca center.
    val userLocation = remember(parsedUserId, products) {
        val id = parsedUserId ?: return@remember GeoPoint(33.5731, -7.5898)
        val located = products.firstOrNull { it.merchantId == id && (it.latitude != 0.0 || it.longitude != 0.0) }
        if (located != null) GeoPoint(located.latitude, located.longitude)
        else GeoPoint(33.5731, -7.5898)
    }

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("مسح QR / باركود", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text("QR مربع أو باركود مخطط — حقيقي", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black)
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color.Black)
        ) {
            // Camera viewport
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 16.dp)
            ) {
                if (hasCameraPermission) {
                    AndroidView(
                        factory = { previewView },
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(20.dp))
                            .border(1.dp, BrandLight.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(AppRadius.xl))
                            .background(LocalAppColors.current.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.NoPhotography, contentDescription = "لا توجد كاميرا", tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(48.dp))
                            Spacer(Modifier.height(12.dp))
                            Text(
                                scanMessage,
                                color = Color.White.copy(alpha = 0.8f),
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(
                                onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                                colors = ButtonDefaults.buttonColors(containerColor = BrandLight)
                            ) {
                                Text("منح إذن الكاميرا")
                            }
                        }
                    }
                }

                // Scan frame overlay — khfif w zwin, y9ra QR moraba3 + barcode mostatil
                if (hasCameraPermission) {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(280.dp)
                                .height(180.dp)
                                .border(2.dp, BrandLight, RoundedCornerShape(16.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            // corner accents
                            Box(modifier = Modifier.align(Alignment.TopStart).size(22.dp).border(3.dp, BrandLight, RoundedCornerShape(topStart = 14.dp)))
                            Box(modifier = Modifier.align(Alignment.TopEnd).size(22.dp).border(3.dp, BrandLight, RoundedCornerShape(topEnd = 14.dp)))
                            Box(modifier = Modifier.align(Alignment.BottomStart).size(22.dp).border(3.dp, BrandLight, RoundedCornerShape(bottomStart = 14.dp)))
                            Box(modifier = Modifier.align(Alignment.BottomEnd).size(22.dp).border(3.dp, BrandLight, RoundedCornerShape(bottomEnd = 14.dp)))
                            Text(
                                text = "QR / Barcode",
                                color = Color.White.copy(alpha = 0.9f),
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                letterSpacing = 2.sp,
                                modifier = Modifier
                                    .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                            // scan line animation — khfif
                            val infiniteTransition = androidx.compose.animation.core.rememberInfiniteTransition(label = "scan")
                            val scanY by infiniteTransition.animateFloat(
                                initialValue = 0f,
                                targetValue = 1f,
                                animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                                    animation = androidx.compose.animation.core.tween(1600, easing = androidx.compose.animation.core.LinearEasing),
                                    repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
                                ),
                                label = "scanY"
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .offset(y = (scanY * 156).dp)
                                    .fillMaxWidth(0.92f)
                                    .height(2.dp)
                                    .background(
                                        androidx.compose.ui.graphics.Brush.horizontalGradient(
                                            listOf(Color.Transparent, BrandLight, Color.Transparent)
                                        ),
                                        RoundedCornerShape(1.dp)
                                    )
                                    .shadow(4.dp, RoundedCornerShape(1.dp), spotColor = BrandLight)
                            )
                        }
                        Text(
                            text = "QR مربع أو باركود مستطيل — ضعه داخل الإطار",
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    Text(
                        text = scanMessage,
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp)
                            .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // Bottom: upload from gallery
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                PrimaryButton(
                    text = "رفع QR من الهاتف",
                    onClick = {
                        galleryLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Default.PhotoLibrary
                )
            }

            if (galleryError != null) {
                Text(
                    text = galleryError ?: "",
                    color = Color(0xFFF87171),
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }
        }
    }

    // ── Result dialog ───────────────────────────────────────
    val raw = detectedRaw
    if (raw != null) {
        androidx.compose.ui.window.Dialog(onDismissRequest = {
            detectedRaw = null
            scanLock.set(false)
        }) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color(0xFF12111F),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (parsedUserId != null && parsedUser == null) {
                        // User QR, but this user is not in the local database yet.
                        Icon(
                            Icons.Default.PersonOff,
                            contentDescription = null,
                            tint = Color(0xFFF59E0B),
                            modifier = Modifier
                                .size(40.dp)
                                .align(Alignment.CenterHorizontally)
                        )
                        Text(
                            "المستخدم غير موجود",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            "هذا الرمز لا يتوافق مع أي حساب في التطبيق. تأكد من تحديث المنتجات والمتاجر ثم حاول مجددًا.",
                            color = Color.White.copy(alpha = 0.8f),
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                        PrimaryButton(
                            text = "مسح رمز آخر",
                            onClick = {
                                detectedRaw = null
                                scanLock.set(false)
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (parsedUserId != null && parsedUser != null) {
                        // ── User found: follow + see them on the map ──
                        val target = parsedUser
                        val isFollowed = target.id in followingIds
                        val isSelf = target.id == currentUserId
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (isFollowed) "أنت تتابع هذا المتجر ✓" else "تم العثور على المستخدم",
                                color = if (isFollowed) Color(0xFF4CAF50) else Color.White,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                if (isFollowed) Icons.Default.CheckCircle else Icons.Default.QrCodeScanner,
                                null,
                                tint = if (isFollowed) Color(0xFF4CAF50) else BrandLight,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (target.avatarUri.isNotBlank()) {
                                AsyncImage(
                                    model = target.avatarUri,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(64.dp)
                                        .clip(RoundedCornerShape(50))
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(64.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(BrandLight),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        target.name.take(1).uppercase(),
                                        color = Color.White,
                                        fontWeight = FontWeight.Black,
                                        fontSize = 24.sp
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    target.name,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "${target.followersCount} متابع",
                                    color = Color.White.copy(alpha = 0.6f),
                                    fontSize = 12.sp
                                )
                            }
                        }
                        if (!isSelf) {
                            Button(
                                onClick = { onFollowToggle(target.id) },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isFollowed) Color(0xFF374151) else BrandLight
                                )
                            ) {
                                Icon(
                                    if (isFollowed) Icons.Default.Check else Icons.Default.PersonAdd,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (isFollowed) "متابَع ✓" else "متابعة",
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        // ── Mini map: scanned user's shop location ──
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(180.dp)
                                .clip(RoundedCornerShape(14.dp))
                        ) {
                            OsmMapView(
                                center = userLocation,
                                markers = listOf(userLocation),
                                enabled = false
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(8.dp)
                                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    "موقع المتجر على الخريطة",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    detectedRaw = null
                                    scanLock.set(false)
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.3f))
                            ) {
                                Text("مسح آخر", color = Color.White)
                            }
                            Button(
                                onClick = { onOpenMerchant(target.id) },
                                modifier = Modifier.weight(1.5f),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = BrandLight)
                            ) {
                                Text("عرض الحساب", fontWeight = FontWeight.Bold)
                            }
                        }
                    } else if (parsedProduct == null) {
                        Icon(
                            Icons.Default.Info,
                            contentDescription = null,
                            tint = Color(0xFFF59E0B),
                            modifier = Modifier
                                .size(40.dp)
                                .align(Alignment.CenterHorizontally)
                        )
                        Text(
                            "المنتج غير موجود",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            raw.take(120),
                            color = Color.White.copy(alpha = 0.6f),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            "هذا الرمز لا يتوافق مع أي منتج في التطبيق.",
                            color = Color.White.copy(alpha = 0.8f),
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                        PrimaryButton(
                            text = "مسح رمز آخر",
                            onClick = {
                                detectedRaw = null
                                scanLock.set(false)
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        // Product found — organized card (safe: parsedProduct null-guarded
                        // by the else-if above; smart-cast to non-null, no return needed).
                        val product = parsedProduct
                        val images = remember(product) {
                            buildList {
                                val logo = product.logoUri
                                if (logo.isNotBlank() && logo != "default_logo") add(logo)
                                if (product.imagesUris.isNotBlank()) addAll(product.imagesUris.split(","))
                            }.distinct()
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "تم العثور على المنتج ✓",
                                color = Success,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(Icons.Default.Verified, contentDescription = "منتج موثّق", tint = Success, modifier = Modifier.size(20.dp))
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            AsyncImage(
                                model = images.firstOrNull(),
                                contentDescription = product.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(RoundedCornerShape(AppRadius.md))
                                    .background(Color.White.copy(alpha = 0.08f))
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    product.title,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "${product.price} ${product.currency}",
                                    color = Color(0xFFC5A862),
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 15.sp
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    product.merchantName,
                                    color = Color.White.copy(alpha = 0.6f),
                                    fontSize = 12.sp
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    detectedRaw = null
                                    scanLock.set(false)
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.3f))
                            ) {
                                Text("مسح آخر", color = Color.White)
                            }
                            Button(
                                onClick = { onOpenProduct(product.id) },
                                modifier = Modifier.weight(1.5f),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = BrandLight)
                            ) {
                                Text("عرض المنتج", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Extracts a product id from a scanned QR value.
 * Accepts: "ghassanstore://product/{id}" / "https://ghassanstore.ma/product/{id}"
 * or a raw id that matches a stored product id.
 */
fun parseProductId(raw: String): String? {
    val trimmed = raw.trim()
    val withoutScheme = trimmed
        .replace("ghassanstore://product/", "")
        .replace("ghassanstore://p/", "")
        .replace("https://ghassanstore.ma/product/", "")
        .replace("https://api.ghassanstore.ma/product/", "")
        .trimEnd('/')
    if (withoutScheme == trimmed && !trimmed.startsWith("ghassanstore://") && !trimmed.contains("ghassanstore.ma")) {
        // raw id candidate
        return trimmed.takeIf { it.length in 6..80 && !it.contains(" ") && it.all { c -> c.isLetterOrDigit() || c == '_' || c == '-' } }
    }
    return withoutScheme.takeIf { it.isNotBlank() && it != trimmed }
}