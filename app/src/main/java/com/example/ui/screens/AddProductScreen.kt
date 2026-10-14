package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil3.compose.AsyncImage
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.ProductViewModel
import kotlinx.coroutines.launch

import androidx.lifecycle.compose.collectAsStateWithLifecycle
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddProductScreen(
    productViewModel: ProductViewModel,
    onBack: () -> Unit,
    onSuccess: () -> Unit
) {
    val context = LocalContext.current
    val isLoading by productViewModel.isLoading.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()

    var title by rememberSaveable { mutableStateOf("") }
    var price by rememberSaveable { mutableStateOf("") }
    var stock by rememberSaveable { mutableStateOf("10") }
    var category by rememberSaveable { mutableStateOf("إلكترونيات") }
    var currency by rememberSaveable { mutableStateOf("MAD") }
    var description by rememberSaveable { mutableStateOf("") }
    var whatsappNumber by rememberSaveable { mutableStateOf("+212") }
    var categoryExpanded by rememberSaveable { mutableStateOf(false) }
    var currencyExpanded by rememberSaveable { mutableStateOf(false) }
    var productImages by rememberSaveable(stateSaver = listSaver<List<String>, String>(save = { it }, restore = { it })) { mutableStateOf(listOf<String>()) }
    var useDelivery by rememberSaveable { mutableStateOf(false) }
    var facebookLink by rememberSaveable { mutableStateOf("") }
    var instagramLink by rememberSaveable { mutableStateOf("") }
    var geoLat by rememberSaveable { mutableStateOf(0.0) }
    var geoLng by rememberSaveable { mutableStateOf(0.0) }
    var geoAddress by rememberSaveable { mutableStateOf("") }
    var geoZone by rememberSaveable { mutableStateOf("") }
    var zoneExpanded by rememberSaveable { mutableStateOf(false) }
    var isLocating by rememberSaveable { mutableStateOf(false) }
    var selectedCompanies by remember { mutableStateOf(setOf<String>()) }
    var hasLocationPermission by remember {
        mutableStateOf(com.example.core.util.GeoUtils.hasLocationPermission(context))
    }

    val multiplePhotoPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) productImages = productImages + uris.map { it.toString() }
    }

    val addProductMediaPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms.values.none { it }) {
            Toast.makeText(context, "إذن الوسائط مطلوب لاختيار الصور", Toast.LENGTH_SHORT).show()
        }
    }
    fun ensureAddProductMediaPermission(onGranted: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 33) {
            val hasImages = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            val hasVideo = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
            val hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (!hasImages || !hasVideo || !hasAudio) {
                addProductMediaPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VIDEO,
                        Manifest.permission.READ_MEDIA_AUDIO
                    )
                )
            }
        }
        onGranted()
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

    val categories = listOf("إلكترونيات", "سيارات", "ملابس", "منازل", "هواتف", "حواسيب", "ساعات", "عقارات", "أدوات", "صحة وجمال", "رياضة", "كتب", "ألعاب", "خدمات", "أخرى")
    val currencies = listOf("MAD", "USD", "EUR", "GBP", "SAR")
    val companies = remember {
        listOf(
            Triple("catm", "CATM", "212522000000"),
            Triple("amana", "أمانة", "212522111111")
        )
    }

    val filledSteps = (if (productImages.isNotEmpty()) 1 else 0) +
        (if (title.isNotBlank() && price.toDoubleOrNull()?.let { it > 0 } == true) 1 else 0)

    fun tryPublish() {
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
                    facebookLink, instagramLink,
                    "", "", ""
                ) { published ->
                    if (published) {
                        Toast.makeText(context, "تم نشر المنتج بنجاح", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "تم الحفظ محلياً — سيُنشر تلقائياً عند توفر الاتصال", Toast.LENGTH_LONG).show()
                    }
                    onSuccess()
                }
            }
        }
    }

    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            AddProductTopBar(onBack = onBack, filledSteps = filledSteps)
        },
        bottomBar = {
            AddProductPublishBar(isLoading = isLoading, onPublish = ::tryPublish)
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Spacer(Modifier.height(4.dp))

            EditorSectionCard(number = "1", title = "صور المنتج", subtitle = "أول صورة هي الغلاف — حتى 6 صور") {
                val coverImage = productImages.firstOrNull()
                if (coverImage == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(170.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(BrandLight.copy(alpha = 0.16f), Color(0xFF6366F1).copy(alpha = 0.10f))
                                )
                            )
                            .border(1.5.dp, BrandLight.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                            .clickable { ensureAddProductMediaPermission { multiplePhotoPickerLauncher.launch("image/*") } },
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(60.dp)
                                    .background(Brush.linearGradient(GradientBrand), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.AddPhotoAlternate, null, tint = Color.White, modifier = Modifier.size(28.dp))
                            }
                            Text("اضغط لإضافة صور", color = BrandLight, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text("JPG / PNG / WEBP", color = LocalAppColors.current.onSurfaceMuted, fontSize = 11.sp)
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp)
                                .clip(RoundedCornerShape(18.dp))
                        ) {
                            AsyncImage(
                                model = coverImage,
                                contentDescription = "غلاف المنتج",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f))))
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(10.dp)
                                    .background(BrandLight, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("الغلاف", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            IconButton(
                                onClick = { productImages = productImages.drop(1) },
                                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(30.dp)
                                    .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                            ) {
                                Icon(Icons.Default.Close, "حذف", tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            itemsIndexed(productImages) { index, uri ->
                                Box(
                                    modifier = Modifier
                                        .size(72.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .border(
                                            2.dp,
                                            if (index == 0) BrandLight else LocalAppColors.current.border,
                                            RoundedCornerShape(14.dp)
                                        )
                                        .clickable {
                                            productImages = listOf(uri) + productImages.filterIndexed { i, _ -> i != index }
                                        }
                                ) {
                                    AsyncImage(model = uri, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                    if (index != 0) {
                                        IconButton(
                                            onClick = { productImages = productImages.filterIndexed { i, _ -> i != index } },
                                            modifier = Modifier.align(Alignment.TopEnd).size(22.dp)
                                                .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                                        ) {
                                            Icon(Icons.Default.Close, "حذف", tint = Color.White, modifier = Modifier.size(12.dp))
                                        }
                                    }
                                }
                            }
                            item {
                                Box(
                                    modifier = Modifier
                                        .size(72.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .border(1.5.dp, BrandLight.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                                        .background(BrandLight.copy(alpha = 0.10f))
                                        .clickable { ensureAddProductMediaPermission { multiplePhotoPickerLauncher.launch("image/*") } },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.Add, null, tint = BrandLight, modifier = Modifier.size(24.dp))
                                }
                            }
                        }
                    }
                }
            }

            EditorSectionCard(number = "2", title = "معلومات المنتج", subtitle = "الاسم والسعر والفئة") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    GsTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = "اسم المنتج *",
                        placeholder = "مثال: iPhone 15",
                        leadingIcon = Icons.Default.ShoppingBag,
                        modifier = Modifier.fillMaxWidth()
                    )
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
                                modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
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
                            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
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
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        GsTextField(
                            value = stock,
                            onValueChange = { stock = it },
                            label = "الكمية",
                            leadingIcon = Icons.Default.Inventory,
                            modifier = Modifier.weight(1f)
                        )
                        GsTextField(
                            value = whatsappNumber,
                            onValueChange = { whatsappNumber = it },
                            label = "واتساب",
                            leadingIcon = Icons.Default.Phone,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    GsTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = "الوصف التسويقي",
                        placeholder = "اكتب وصفاً جذاباً...",
                        modifier = Modifier.fillMaxWidth().height(120.dp),
                        singleLine = false
                    )
                }
            }

            EditorSectionCard(number = "3", title = "الموقع (اختياري)", subtitle = "اظهر منتجك على الخريطة") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                if (!hasLocationPermission) locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                                else locateProduct()
                            },
                            shape = RoundedCornerShape(12.dp),
                            enabled = !isLocating,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BrandLight),
                            border = androidx.compose.foundation.BorderStroke(1.5.dp, BrandLight.copy(alpha = 0.6f))
                        ) {
                            if (isLocating) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = BrandLight)
                            } else {
                                Icon(Icons.Default.MyLocation, null, tint = BrandLight, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("GPS", color = BrandLight, fontWeight = FontWeight.Bold)
                            }
                        }
                        if (geoLat != 0.0 || geoLng != 0.0) {
                            Text(
                                com.example.core.util.GeoUtils.formatCoordinates(geoLat, geoLng),
                                color = Success, fontSize = 12.sp, fontWeight = FontWeight.Bold
                            )
                        } else {
                            Text("لم يحدد بعد", color = LocalAppColors.current.onSurfaceMuted, fontSize = 12.sp)
                        }
                    }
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
                            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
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
                            com.example.core.util.GeoUtils.commercialZones.forEach { zone ->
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
                    if (geoLat != 0.0 || geoLng != 0.0) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(150.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(14.dp))
                        ) {
                            com.example.ui.components.OsmMapView(
                                center = org.osmdroid.util.GeoPoint(geoLat, geoLng),
                                markers = listOf(org.osmdroid.util.GeoPoint(geoLat, geoLng)),
                                enabled = false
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

            EditorSectionCard(number = "4", title = "التوصيل والتواصل", subtitle = "اختياري — زيد ثقة المشتري") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier.size(38.dp)
                                    .background(Brush.linearGradient(listOf(Color(0xFF3B82F6), Color(0xFF2563EB))), RoundedCornerShape(11.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.LocalShipping, null, tint = Color.White, modifier = Modifier.size(20.dp))
                            }
                            Text("شركات التوصيل", color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                        Switch(
                            checked = useDelivery,
                            onCheckedChange = { useDelivery = it },
                            colors = SwitchDefaults.colors(checkedThumbColor = BrandLight, checkedTrackColor = BrandLight.copy(alpha = 0.5f))
                        )
                    }
                    AnimatedVisibility(visible = useDelivery, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            companies.forEach { (id, name, phone) ->
                                val selected = id in selectedCompanies
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (selected) BrandLight.copy(alpha = 0.14f) else LocalAppColors.current.surfaceVariant)
                                        .border(1.5.dp, if (selected) BrandLight else Color.Transparent, RoundedCornerShape(12.dp))
                                        .clickable {
                                            selectedCompanies = if (selected) selectedCompanies - id else selectedCompanies + id
                                        }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier.size(38.dp)
                                            .background(if (selected) Brush.linearGradient(GradientBrand) else Brush.linearGradient(listOf(Color.Gray.copy(alpha = 0.25f), Color.Gray.copy(alpha = 0.15f))), CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(name.take(1), color = Color.White, fontWeight = FontWeight.Bold)
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(name, color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                        Text(phone, color = LocalAppColors.current.onSurfaceMuted, fontSize = 11.sp)
                                    }
                                    Icon(
                                        if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                        null,
                                        tint = if (selected) BrandLight else LocalAppColors.current.onSurfaceMuted,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }
                    }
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

            Spacer(Modifier.height(96.dp))
        }
    }
}

@Composable
private fun AddProductTopBar(onBack: () -> Unit, filledSteps: Int) {
    val isDark = LocalAppColors.current.isDark
    val heroTop = if (isDark) Color(0xFF1A0A3D) else BrandLight.copy(alpha = 0.16f)
    val titleColor = if (isDark) Color.White else LocalAppColors.current.onBackground
    val subtitleColor = if (isDark) Color(0xFF9CA3AF) else LocalAppColors.current.onSurfaceMuted
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(heroTop, LocalAppColors.current.background)
                )
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(42.dp)
                    .background(LocalAppColors.current.surfaceVariant, CircleShape)
                    .border(1.dp, LocalAppColors.current.border, CircleShape)
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع", tint = LocalAppColors.current.onBackground)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text("منتج جديد", fontWeight = FontWeight.Black, fontSize = 20.sp, color = titleColor)
                Text("4 خطوات سريعة للنشر", fontSize = 12.sp, color = subtitleColor)
            }

            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(46.dp)) {
                CircularProgressIndicator(
                    progress = { (filledSteps + 1) / 3f },
                    modifier = Modifier.fillMaxSize(),
                    color = BrandLight,
                    trackColor = subtitleColor.copy(alpha = 0.25f),
                    strokeWidth = 4.dp
                )
                Text("${filledSteps + 1}/3", color = titleColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun AddProductPublishBar(isLoading: Boolean, onPublish: () -> Unit) {
    Surface(
        color = LocalAppColors.current.background.copy(alpha = 0.96f),
        tonalElevation = 8.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Button(
            onClick = onPublish,
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .height(56.dp)
                .shadow(10.dp, RoundedCornerShape(18.dp), spotColor = BrandLight.copy(alpha = 0.45f)),
            colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
            contentPadding = PaddingValues(),
            shape = RoundedCornerShape(18.dp),
            enabled = !isLoading
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.horizontalGradient(listOf(Color(0xFFAB3CF7), Brand, Color(0xFF6366F1))), RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), color = Color.White, strokeWidth = 2.5.dp)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.RocketLaunch, null, tint = Color.White, modifier = Modifier.size(20.dp))
                        Text("نشر المنتج في المتجر", color = Color.White, fontWeight = FontWeight.Black, fontSize = 16.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorSectionCard(
    number: String,
    title: String,
    subtitle: String,
    content: @Composable ColumnScope.() -> Unit
) {
    var visible by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(400)) + slideInVertically(tween(400)) { it / 4 }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(4.dp, RoundedCornerShape(20.dp))
                .clip(RoundedCornerShape(20.dp))
                .background(LocalAppColors.current.surface)
                .border(1.dp, LocalAppColors.current.border.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier.size(30.dp)
                        .background(Brush.linearGradient(GradientBrand), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(number, color = Color.White, fontWeight = FontWeight.Black, fontSize = 14.sp)
                }
                Column {
                    Text(title, color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Black, fontSize = 16.sp)
                    Text(subtitle, color = LocalAppColors.current.onSurfaceMuted, fontSize = 12.sp)
                }
            }
            HorizontalDivider(color = LocalAppColors.current.border.copy(alpha = 0.5f), thickness = 0.5.dp)
            content()
        }
    }
}
