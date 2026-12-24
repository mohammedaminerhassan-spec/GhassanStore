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
private const val kMaxProductImages = 6

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddProductScreen(
    productViewModel: ProductViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel(),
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
    var whatsappNumber by rememberSaveable { mutableStateOf("") }
    var categoryExpanded by rememberSaveable { mutableStateOf(false) }
    var currencyExpanded by rememberSaveable { mutableStateOf(false) }
    var productImages by rememberSaveable(stateSaver = listSaver<List<String>, String>(save = { it }, restore = { it })) { mutableStateOf(listOf<String>()) }
    var facebookLink by rememberSaveable { mutableStateOf("") }
    var instagramLink by rememberSaveable { mutableStateOf("") }
    var geoLat by rememberSaveable { mutableStateOf(0.0) }
    var geoLng by rememberSaveable { mutableStateOf(0.0) }
    var geoAddress by rememberSaveable { mutableStateOf("") }
    var geoZone by rememberSaveable { mutableStateOf("") }
    var zoneExpanded by rememberSaveable { mutableStateOf(false) }
    var isLocating by rememberSaveable { mutableStateOf(false) }
    var hasLocationPermission by remember {
        mutableStateOf(com.example.core.util.GeoUtils.hasLocationPermission(context))
    }
    val multiplePhotoPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val remaining = (kMaxProductImages - productImages.size).coerceAtLeast(0)
        if (remaining == 0) {
            Toast.makeText(context, "الحد الأقصى $kMaxProductImages صور", Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        val pickedUris = uris.take(remaining)
        // Persist NOW: GetMultipleContents grants are temporary, so storing the raw
        // content:// strings breaks previews/uploads after process death/reboot.
        // Copy into app-private storage and keep the durable paths in state.
        coroutineScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val copied = pickedUris.map { uri ->
                com.example.data.media.MediaStorage.copyUriToPersistent(context, uri, prefix = "product")
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                productImages = (productImages + copied).distinct()
            }
        }
        if (uris.size > remaining) {
            Toast.makeText(context, "تمت إضافة $remaining صورة فقط (الحد $kMaxProductImages)", Toast.LENGTH_SHORT).show()
        }
    }
    fun ensureAddProductMediaPermission(onGranted: () -> Unit) {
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
    val categories = com.example.ui.state.CategoryConstants.NAMES
    val currencies = listOf("MAD", "USD", "EUR", "GBP", "SAR")
    val mediaDone = productImages.isNotEmpty()
    val detailsDone = title.isNotBlank() && (price.toDoubleOrNull() ?: 0.0) > 0.0
    val locationDone = geoLat != 0.0 || geoLng != 0.0 || geoAddress.isNotBlank()
    val contactDone = (whatsappNumber.isNotBlank() && whatsappNumber != "+212") ||
        facebookLink.isNotBlank() || instagramLink.isNotBlank()
    val filledSteps = listOf(mediaDone, detailsDone, locationDone, contactDone).count { it }
    val totalSteps = 4
    var titleError by rememberSaveable { mutableStateOf<String?>(null) }
    var priceError by rememberSaveable { mutableStateOf<String?>(null) }
    var stockError by rememberSaveable { mutableStateOf<String?>(null) }
    var publishAttempted by rememberSaveable { mutableStateOf(false) }
    val scrollState = rememberSaveable(saver = androidx.compose.foundation.ScrollState.Saver) {
        androidx.compose.foundation.ScrollState(0)
    }
    val missingLabel = buildList {
        if (productImages.isEmpty()) add("الصور")
        if (title.isBlank()) add("الاسم")
        val p = price.toDoubleOrNull()
        if (p == null || !p.isFinite() || p <= 0.0) add("السعر")
    }.takeIf { it.isNotEmpty() }?.joinToString("، ", prefix = "ناقص: ")
    var showCancelPublishConfirm by remember { mutableStateOf(false) }
    fun requestBack() {
        if (isLoading) showCancelPublishConfirm = true else onBack()
    }
    androidx.activity.compose.BackHandler(enabled = isLoading) {
        showCancelPublishConfirm = true
    }
    fun tryPublish() {
        publishAttempted = true
        val p = price.toDoubleOrNull()
        val parsedStock = stock.toIntOrNull()
        titleError = when {
            title.isBlank() -> "اكتب اسم المنتج"
            title.length > 200 -> "اسم المنتج طويل جداً (200 حرف كحد أقصى)"
            else -> null
        }
        priceError = when {
            p == null || !p.isFinite() -> "أدخل سعراً صحيحاً"
            p <= 0.0 -> "أدخل سعراً صحيحاً"
            p > 1_000_000.0 -> "السعر خارج النطاق المسموح"
            else -> null
        }
        stockError = when {
            parsedStock == null -> "أدخل كمية صحيحة"
            parsedStock < 0 -> "الكمية لا يمكن أن تكون سالبة"
            parsedStock > 100_000 -> "الكمية خارج النطاق المسموح"
            else -> null
        }
        if (titleError != null || priceError != null || stockError != null) {
            coroutineScope.launch { scrollState.animateScrollTo(0) }
        }
        when {
            titleError != null -> Toast.makeText(context, titleError!!, Toast.LENGTH_SHORT).show()
            priceError != null -> Toast.makeText(context, priceError!!, Toast.LENGTH_SHORT).show()
            stockError != null -> Toast.makeText(context, stockError!!, Toast.LENGTH_SHORT).show()
            p == null -> Toast.makeText(context, "أدخل سعراً صحيحاً", Toast.LENGTH_SHORT).show()
            else -> {
                productViewModel.addProduct(
                    title, description, category,
                    parsedStock ?: 10,
                    p, currency,
                    productImages.firstOrNull() ?: "",
                    productImages.joinToString(","),
                    "",
                    whatsappNumber,
                    geoLat, geoLng, geoAddress, geoZone,
                    facebookLink, instagramLink,
                    "", "", ""
                ) { result ->
                    when {
                        result.acceptedByServer && result.isVisible && result.moderationStatus == "approved" ->
                            Toast.makeText(context, "تم نشر المنتج بنجاح", Toast.LENGTH_SHORT).show()
                        result.acceptedByServer && result.moderationStatus == "pending" ->
                            Toast.makeText(context, "تم إرسال المنتج للمراجعة، وسيظهر بعد الموافقة", Toast.LENGTH_LONG).show()
                        result.acceptedByServer && result.moderationStatus == "rejected" ->
                            Toast.makeText(context, "تم رفض المنتج بعد المراجعة", Toast.LENGTH_LONG).show()
                        result.savedLocally ->
                            Toast.makeText(context, "تم الحفظ محلياً — سيُنشر تلقائياً عند توفر الاتصال", Toast.LENGTH_LONG).show()
                        else ->
                            Toast.makeText(context, "تعذر إرسال المنتج، حاول مرة أخرى", Toast.LENGTH_LONG).show()
                    }
                    if (result.acceptedByServer || result.savedLocally) onSuccess()
                }
            }
        }
    }
    if (showCancelPublishConfirm) {
        AlertDialog(
            onDismissRequest = { showCancelPublishConfirm = false },
            title = { Text("إلغاء النشر؟", fontWeight = FontWeight.Bold) },
            text = { Text("جارٍ نشر المنتج الآن. الرجوع سيُلغي العملية ولن يُحفظ المنتج.") },
            confirmButton = {
                TextButton(onClick = {
                    showCancelPublishConfirm = false
                    productViewModel.cancelAddProduct()
                    onBack()
                }) { Text("إلغاء والرجوع", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showCancelPublishConfirm = false }) { Text("متابعة النشر") }
            }
        )
    }
    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            AddProductTopBar(onBack = ::requestBack, filledSteps = filledSteps)
        },
        bottomBar = {
            AddProductPublishBar(
                isLoading = isLoading,
                onPublish = ::tryPublish,
                readinessLabel = if (publishAttempted) missingLabel else null,
                onCancelPublish = { productViewModel.cancelAddProduct() }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            EditorSectionCard(number = "1", title = "صور المنتج", subtitle = "أول صورة هي الغلاف — حتى $kMaxProductImages صور") {
                val coverImage = productImages.firstOrNull()
                if (coverImage == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp)
                            .clip(RoundedCornerShape(AppRadius.lg))
                            .background(LocalAppColors.current.surfaceVariant)
                            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), RoundedCornerShape(AppRadius.lg))
                            .clickable { ensureAddProductMediaPermission { multiplePhotoPickerLauncher.launch("image/*") } },
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(60.dp)
                                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.AddPhotoAlternate, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(28.dp))
                            }
                            Text("اضغط لإضافة صور", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            Text("JPG / PNG / WEBP", color = LocalAppColors.current.onSurfaceMuted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "${productImages.size}/$kMaxProductImages صور — أول صورة هي الغلاف، اضغط على صورة لجعلها الغلاف",
                            style = MaterialTheme.typography.labelSmall,
                            color = LocalAppColors.current.onSurfaceMuted
                        )
                        val cells: List<String?> = productImages +
                            if (productImages.size < kMaxProductImages) listOf(null) else emptyList()
                        cells.chunked(3).forEachIndexed { rowIdx, rowCells ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                rowCells.forEachIndexed { colIdx, uri ->
                                    val index = rowIdx * 3 + colIdx
                                    if (uri == null) {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .aspectRatio(1f)
                                                .clip(RoundedCornerShape(14.dp))
                                                .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
                                                .clickable { ensureAddProductMediaPermission { multiplePhotoPickerLauncher.launch("image/*") } },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Default.Add, contentDescription = "إضافة صورة", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                                        }
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .aspectRatio(1f)
                                                .clip(RoundedCornerShape(14.dp))
                                                .border(
                                                    2.dp,
                                                    if (index == 0) MaterialTheme.colorScheme.primary else LocalAppColors.current.border,
                                                    RoundedCornerShape(14.dp)
                                                )
                                                .clickable {
                                                    productImages = listOf(uri) + productImages.filterIndexed { i, _ -> i != index }
                                                }
                                        ) {
                                            AsyncImage(
                                                model = com.example.core.util.MediaUtils.resolveMediaUrl(uri),
                                                contentDescription = if (index == 0) "غلاف المنتج" else "صورة المنتج ${index + 1}",
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop
                                            )
                                            if (index == 0) {
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.TopStart)
                                                        .padding(6.dp)
                                                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp))
                                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                                ) {
                                                    Text("الغلاف", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                            IconButton(
                                                onClick = { productImages = productImages.filterIndexed { i, _ -> i != index } },
                                                modifier = Modifier.align(Alignment.TopEnd).size(48.dp)
                                                    .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                                            ) {
                                                Icon(Icons.Default.Close, "حذف الصورة", tint = Color.White, modifier = Modifier.size(20.dp))
                                            }
                                        }
                                    }
                                }
                                repeat(3 - rowCells.size) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
            EditorSectionCard(number = "2", title = "معلومات المنتج", subtitle = "الاسم والسعر والفئة", animateEntrance = false) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    GsTextField(
                        value = title,
                        onValueChange = {
                            title = it
                            if (publishAttempted) titleError = null
                        },
                        label = "اسم المنتج *",
                        placeholder = "مثال: iPhone 15",
                        leadingIcon = Icons.Default.ShoppingBag,
                        isError = titleError != null,
                        errorText = titleError,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        GsTextField(
                            value = price,
                            onValueChange = {
                                val filtered = it.filter { c -> c.isDigit() || c == '.' || c == ',' }
                                price = filtered.replace(',', '.')
                                if (publishAttempted) priceError = null
                            },
                            label = "السعر *",
                            leadingIcon = Icons.Default.AttachMoney,
                            isError = priceError != null,
                            errorText = priceError,
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = KeyboardType.Decimal
                            ),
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
                                label = { Text("العملة") },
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
                            leadingIcon = { Icon(Icons.Default.Category, null, tint = MaterialTheme.colorScheme.primary) },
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
                            onValueChange = {
                                stock = it.filter { c -> c.isDigit() }.take(6)
                                if (publishAttempted) stockError = null
                            },
                            label = "الكمية",
                            leadingIcon = Icons.Default.Inventory,
                            isError = stockError != null,
                            errorText = stockError,
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = KeyboardType.Number
                            ),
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
                        onValueChange = { if (it.length <= 5000) description = it },
                        label = "الوصف التسويقي",
                        placeholder = "اكتب وصفاً جذاباً...",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = false,
                        minHeight = 120.dp,
                        maxLines = 8
                    )
                }
            }
            EditorSectionCard(number = "3", title = "الموقع (اختياري)", subtitle = "اظهر منتجك على الخريطة", animateEntrance = false) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                if (!hasLocationPermission) locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                                else locateProduct()
                            },
                            modifier = Modifier.widthIn(min = 96.dp),
                            shape = RoundedCornerShape(AppRadius.sm),
                            enabled = !isLocating,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                        ) {
                            if (isLocating) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                            } else {
                                Icon(Icons.Default.MyLocation, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("GPS", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            }
                        }
                        if (geoLat != 0.0 || geoLng != 0.0) {
                            Text(
                                com.example.core.util.GeoUtils.formatCoordinates(geoLat, geoLng),
                                style = MaterialTheme.typography.labelMedium,
                                color = LocalAppColors.current.success, fontWeight = FontWeight.Bold
                            )
                        } else {
                            Text("لم يحدد بعد", style = MaterialTheme.typography.labelMedium, color = LocalAppColors.current.onSurfaceMuted)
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
                            leadingIcon = { Icon(Icons.Default.Store, null, tint = MaterialTheme.colorScheme.primary) },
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
            EditorSectionCard(number = "4", title = "التواصل", subtitle = "اختياري — زيد ثقة المشتري", animateEntrance = false) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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

        }
    }
}
@Composable
private fun AddProductTopBar(onBack: () -> Unit, filledSteps: Int) {
    val colors = LocalAppColors.current
    Surface(
        color = colors.surface,
        shadowElevation = 2.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(40.dp)
                        .background(colors.surfaceVariant, CircleShape)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع", tint = colors.onSurface)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "استوديو نشر المنتج",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = colors.onSurface
                    )
                    Text(
                        "أضف صوراً واضحة وتفاصيل دقيقة لجذب المشترين",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceMuted
                    )
                }
                Surface(
                    shape = RoundedCornerShape(AppRadius.lg),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = "\u200E$filledSteps / 4\u200E",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            LinearProgressIndicator(
                progress = { (filledSteps / 4f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(50)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = colors.surfaceVariant
            )
        }
    }
}
@Composable
private fun AddProductPublishBar(
    isLoading: Boolean,
    onPublish: () -> Unit,
    readinessLabel: String? = null,
    onCancelPublish: (() -> Unit)? = null
) {
    Surface(
        color = LocalAppColors.current.surface,
        shadowElevation = 8.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
        if (readinessLabel != null) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                Text(
                    text = readinessLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        Button(
            onClick = onPublish,
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .height(52.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(),
            enabled = !isLoading
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.5.dp
                )
                Spacer(Modifier.width(10.dp))
                Text("جارٍ النشر…", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        Icons.Default.RocketLaunch,
                        null,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        "نشر المنتج الآن",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
        if (isLoading && onCancelPublish != null) {
            TextButton(
                onClick = onCancelPublish,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .heightIn(min = 48.dp)
            ) {
                Text("إلغاء النشر", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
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
    animateEntrance: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    var visible by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    AnimatedVisibility(
        visible = visible || !animateEntrance,
        enter = fadeIn(tween(400)) + slideInVertically(tween(400)) { it / 4 }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(AppRadius.lg))
                .background(LocalAppColors.current.surface)
                .border(1.dp, LocalAppColors.current.border.copy(alpha = 0.6f), RoundedCornerShape(AppRadius.lg))
                .padding(AppSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.md)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier.size(30.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(number, color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black)
                }
                Column {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = LocalAppColors.current.onSurfaceMuted)
                }
            }
            HorizontalDivider(color = LocalAppColors.current.border.copy(alpha = 0.5f), thickness = 0.5.dp)
            content()
        }
    }
}
