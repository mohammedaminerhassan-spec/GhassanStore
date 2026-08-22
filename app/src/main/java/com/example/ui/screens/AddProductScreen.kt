package com.example.ui.screens

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.ProductViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddProductScreen(
    productViewModel: ProductViewModel,
    onBack: () -> Unit,
    onSuccess: () -> Unit,
    scannedQrValue: String = "",
    onOpenQrScanner: () -> Unit = {}
) {
    val context = LocalContext.current
    val isLoading by productViewModel.isLoading.collectAsState()
    val coroutineScope = rememberCoroutineScope()

    var title by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var stock by remember { mutableStateOf("10") }
    var category by remember { mutableStateOf("إلكترونيات") }
    var currency by remember { mutableStateOf("MAD") }
    var description by remember { mutableStateOf("") }
    var whatsappNumber by remember { mutableStateOf("+212") }
    var categoryExpanded by remember { mutableStateOf(false) }
    var currencyExpanded by remember { mutableStateOf(false) }
    var productImages by remember { mutableStateOf(listOf<String>()) }
    var qrCodeText by remember { mutableStateOf(scannedQrValue) }
    var useDelivery by remember { mutableStateOf(false) }

    LaunchedEffect(scannedQrValue) {
        if (scannedQrValue.isNotBlank()) qrCodeText = scannedQrValue
    }

    val multiplePhotoPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) productImages = productImages + uris.map { it.toString() }
    }

    val categories = listOf("إلكترونيات", "سيارات", "ملابس", "منازل", "هواتف", "حواسيب", "ساعات", "عقارات", "أدوات", "صحة وجمال", "رياضة", "كتب", "ألعاب", "خدمات", "أخرى")
    val currencies = listOf("MAD", "USD", "EUR", "GBP", "SAR")

    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            TopAppBar(
                title = {
                    Text("إضافة منتج جديد", fontWeight = FontWeight.Bold, color = LocalAppColors.current.onBackground, fontSize = 18.sp)
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "رجوع", tint = LocalAppColors.current.onBackground)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalAppColors.current.background)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(Modifier.height(8.dp))

            // Image picker
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .border(2.dp, BrandLight.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                    .background(LocalAppColors.current.surfaceVariant)
                    .clickable { multiplePhotoPickerLauncher.launch("image/*") },
                contentAlignment = Alignment.Center
            ) {
                if (productImages.isNotEmpty()) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        AsyncImage(
                            model = productImages.first(),
                            contentDescription = "صورة المنتج",
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)),
                            contentScale = ContentScale.Crop
                        )
                        IconButton(
                            onClick = { productImages = productImages.drop(1) },
                            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(28.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "حذف", tint = Color.White, modifier = Modifier.size(16.dp))
                        }
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = BrandLight, modifier = Modifier.size(48.dp))
                        Spacer(Modifier.height(8.dp))
                        Text("اضغط لإضافة صورة", color = BrandLight, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            // QR Code Scanner Input
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                GsTextField(
                    value = qrCodeText,
                    onValueChange = { qrCodeText = it },
                    label = "رمز QR (اختياري)",
                    placeholder = "امسح أو اكتب الرمز",
                    leadingIcon = Icons.Default.QrCode2,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onOpenQrScanner,
                    modifier = Modifier
                        .size(50.dp)
                        .background(BrandLight.copy(alpha = 0.2f), RoundedCornerShape(12.dp))
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = "مسح عبر الكاميرا", tint = BrandLight)
                }
            }

            // Product name
            GsTextField(
                value = title,
                onValueChange = { title = it },
                label = "اسم المنتج *",
                placeholder = "مثال: iPhone 15",
                leadingIcon = Icons.Default.ShoppingBag,
                modifier = Modifier.fillMaxWidth()
            )

            // Price + Currency
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                GsTextField(
                    value = price,
                    onValueChange = { price = it },
                    label = "السعر *",
                    leadingIcon = Icons.Default.AttachMoney,
                    modifier = Modifier.weight(1f)
                )
                ExposedDropdownMenuBox(
                    expanded = currencyExpanded,
                    onExpandedChange = { currencyExpanded = it },
                    modifier = Modifier.width(110.dp)
                ) {
                    OutlinedTextField(
                        value = currency,
                        onValueChange = {},
                        readOnly = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = currencyExpanded) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(),
                        shape = RoundedCornerShape(AppRadius.md),
                        colors = gsTextFieldColors()
                    )
                    ExposedDropdownMenu(
                        expanded = currencyExpanded,
                        onDismissRequest = { currencyExpanded = false },
                        containerColor = LocalAppColors.current.surfaceHigh
                    ) {
                        currencies.forEach { curr ->
                            DropdownMenuItem(
                                text = { Text(curr, color = LocalAppColors.current.onBackground) },
                                onClick = { currency = curr; currencyExpanded = false }
                            )
                        }
                    }
                }
            }

            // Category
            ExposedDropdownMenuBox(
                expanded = categoryExpanded,
                onExpandedChange = { categoryExpanded = it }
            ) {
                OutlinedTextField(
                    value = category,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("الفئة") },
                    leadingIcon = { Icon(Icons.Default.Category, null, tint = BrandLight) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = categoryExpanded) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(),
                    shape = RoundedCornerShape(AppRadius.md),
                    colors = gsTextFieldColors()
                )
                ExposedDropdownMenu(
                    expanded = categoryExpanded,
                    onDismissRequest = { categoryExpanded = false },
                    containerColor = LocalAppColors.current.surfaceHigh
                ) {
                    categories.forEach { cat ->
                        DropdownMenuItem(
                            text = { Text(cat, color = LocalAppColors.current.onBackground) },
                            onClick = { category = cat; categoryExpanded = false }
                        )
                    }
                }
            }

            // Stock
            GsTextField(
                value = stock,
                onValueChange = { stock = it },
                label = "الكمية المتاحة",
                leadingIcon = Icons.Default.Inventory,
                modifier = Modifier.fillMaxWidth()
            )

            // Description
            GsTextField(
                value = description,
                onValueChange = { description = it },
                label = "الوصف التسويقي",
                placeholder = "اكتب وصفاً جذاباً...",
                modifier = Modifier.fillMaxWidth().height(120.dp),
                singleLine = false
            )

            // WhatsApp number
            GsTextField(
                value = whatsappNumber,
                onValueChange = { whatsappNumber = it },
                label = "رقم واتساب (اختياري)",
                leadingIcon = Icons.Default.Phone,
                modifier = Modifier.fillMaxWidth()
            )

            // ── Location (geographic) ─────────────────────────────
            var geoLat by remember { mutableStateOf(0.0) }
            var geoLng by remember { mutableStateOf(0.0) }
            var geoAddress by remember { mutableStateOf("") }
            var geoZone by remember { mutableStateOf("") }
            var zoneExpanded by remember { mutableStateOf(false) }
            var isLocating by remember { mutableStateOf(false) }

            // Zones from Neon (fallback to local GeoUtils offline)
            var serverZones by remember {
                mutableStateOf(com.example.core.util.GeoUtils.commercialZones)
            }
            LaunchedEffect(Unit) {
                try {
                    val resp = com.example.data.ai.remote.AiApiClient.service.getZones()
                    val body = resp.body()
                    if (resp.isSuccessful && !body?.zones.isNullOrEmpty()) {
                        serverZones = body!!.zones.map { z ->
                            com.example.core.util.GeoUtils.CommercialZone(z.name, z.region, z.latitude, z.longitude)
                        }
                    }
                } catch (_: Exception) { /* keep local fallback */ }
            }

            var hasLocationPermission by remember {
                mutableStateOf(
                    android.content.pm.PackageManager.PERMISSION_GRANTED ==
                        androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
                )
            }

            fun locateProduct() {
                coroutineScope.launch {
                    isLocating = true
                    val loc = com.example.core.util.GeoUtils.getCurrentLocation(context)
                    if (loc != null) {
                        geoLat = loc.latitude
                        geoLng = loc.longitude
                        com.example.core.util.GeoUtils.findZoneNear(loc.latitude, loc.longitude)?.let { geoZone = "${it.region} — ${it.name}" }
                        com.example.core.util.GeoUtils.reverseGeocode(loc.latitude, loc.longitude)?.let { geoAddress = it }
                        Toast.makeText(context, "تم تحديد موقعك تلقائياً ✓", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "تعذر تحديد الموقع — تأكد من تفعيل GPS", Toast.LENGTH_SHORT).show()
                    }
                    isLocating = false
                }
            }

            val locationPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                hasLocationPermission = granted
                if (granted) locateProduct()
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(LocalAppColors.current.surface)
                    .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(16.dp))
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("الموقع الجغرافي (اختياري)", color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text("حدد مكان محلك لظهوره مع المنتج على الخريطة", color = LocalAppColors.current.onSurfaceMuted, fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                if (!hasLocationPermission) locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                                else locateProduct()
                            },
                            shape = RoundedCornerShape(10.dp),
                            enabled = !isLocating
                        ) {
                            if (isLocating) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = BrandLight)
                                Spacer(Modifier.width(6.dp))
                                Text("...", color = BrandLight)
                            } else {
                                Icon(Icons.Default.MyLocation, null, tint = BrandLight, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("GPS", color = BrandLight, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // Commercial zone dropdown
                    ExposedDropdownMenuBox(
                        expanded = zoneExpanded,
                        onExpandedChange = { zoneExpanded = it }
                    ) {
                        OutlinedTextField(
                            value = geoZone,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("المنطقة التجارية") },
                            leadingIcon = { Icon(Icons.Default.Store, null, tint = BrandLight) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = zoneExpanded) },
                            modifier = Modifier.fillMaxWidth().menuAnchor(),
                            shape = RoundedCornerShape(AppRadius.md),
                            colors = gsTextFieldColors()
                        )
                        ExposedDropdownMenu(
                            expanded = zoneExpanded,
                            onDismissRequest = { zoneExpanded = false },
                            containerColor = LocalAppColors.current.surfaceHigh
                        ) {
                            DropdownMenuItem(
                                text = { Text("بدون منطقة", color = LocalAppColors.current.onBackground) },
                                onClick = { geoZone = ""; zoneExpanded = false }
                            )
                            serverZones.forEach { zone ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text("${zone.region} — ${zone.name}", color = LocalAppColors.current.onBackground, fontSize = 14.sp)
                                            Text(com.example.core.util.GeoUtils.formatCoordinates(zone.lat, zone.lng), color = LocalAppColors.current.onSurfaceMuted, fontSize = 10.sp)
                                        }
                                    },
                                    onClick = {
                                        geoZone = "${zone.region} — ${zone.name}"
                                        if (geoLat == 0.0 && geoLng == 0.0) {
                                            geoLat = zone.lat
                                            geoLng = zone.lng
                                        }
                                        zoneExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    // Mini map preview when a location is set
                    if (geoLat != 0.0 || geoLng != 0.0) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(150.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(12.dp))
                        ) {
                            com.example.ui.components.OsmMapView(
                                center = org.osmdroid.util.GeoPoint(geoLat, geoLng),
                                markers = listOf(org.osmdroid.util.GeoPoint(geoLat, geoLng)),
                                enabled = false
                            )
                            Text(
                                text = com.example.core.util.GeoUtils.formatCoordinates(geoLat, geoLng),
                                color = Color.White,
                                fontSize = 10.sp,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(6.dp)
                                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    GsTextField(
                        value = geoAddress,
                        onValueChange = { geoAddress = it },
                        label = "العنوان الدقيق",
                        placeholder = "مثال: شارع محمد الخامس، رقم 12",
                        leadingIcon = Icons.Default.Place,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            
            // ── Delivery Companies ──────────────────────────────────────
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(LocalAppColors.current.surface)
                    .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(16.dp))
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("شركات التوصيل المعتمدة", color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Switch(
                            checked = useDelivery,
                            onCheckedChange = { useDelivery = it },
                            colors = SwitchDefaults.colors(checkedThumbColor = BrandLight, checkedTrackColor = BrandLight.copy(alpha = 0.5f))
                        )
                    }
                    if (useDelivery) {
                        GsTextField(
                            value = "",
                            onValueChange = {},
                            label = "ابحث عن شركة التوصيل",
                            leadingIcon = Icons.Default.Search,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Box(
                            modifier = Modifier.fillMaxWidth().height(80.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("لا توجد شركات توصيل بعد", color = LocalAppColors.current.onSurfaceMuted, fontSize = 14.sp)
                        }
                    }
                }
            }

            // ── Social links ──────────────────────────────────────
            var facebookLink by remember { mutableStateOf("") }
            var instagramLink by remember { mutableStateOf("") }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(LocalAppColors.current.surface)
                    .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(16.dp))
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("روابط التواصل (اختياري)", color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    GsTextField(
                        value = facebookLink,
                        onValueChange = { facebookLink = it },
                        label = "رابط صفحة فيسبوك",
                        placeholder = "https://facebook.com/...",
                        leadingIcon = Icons.Default.ThumbUp,
                        modifier = Modifier.fillMaxWidth()
                    )
                    GsTextField(
                        value = instagramLink,
                        onValueChange = { instagramLink = it },
                        label = "رابط حساب انستغرام",
                        placeholder = "https://instagram.com/...",
                        leadingIcon = Icons.Default.CameraAlt,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            // Publish button
            Button(
                onClick = {
                    val p = price.toDoubleOrNull()
                    when {
                        title.isBlank() -> Toast.makeText(context, "اكتب اسم المنتج", Toast.LENGTH_SHORT).show()
                        p == null || p <= 0 -> Toast.makeText(context, "أدخل سعراً صحيحاً", Toast.LENGTH_SHORT).show()
                        else -> {
                            productViewModel.addProduct(
                                title, description, category,
                                stock.toIntOrNull() ?: 10,
                                p, currency,
                                productImages.firstOrNull() ?: "",
                                productImages.joinToString(","),
                                "",
                                whatsappNumber,
                                geoLat, geoLng, geoAddress, geoZone,
                                facebookLink, instagramLink
                            )
                            Toast.makeText(context, "تم نشر المنتج بنجاح", Toast.LENGTH_SHORT).show()
                            onSuccess()
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BrandLight),
                shape = RoundedCornerShape(14.dp),
                enabled = !isLoading
            ) {
                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), color = Color.White, strokeWidth = 2.dp)
                } else {
                    Text("نشر المنتج في المتجر", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}
