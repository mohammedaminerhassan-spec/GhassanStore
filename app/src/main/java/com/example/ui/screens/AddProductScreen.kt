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
/** Maximum number of product images the editor accepts. */
private const val kMaxProductImages = 6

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
    // The picker only needs the image permission. Asking for video and audio
    // as well made the prompt far broader than the feature and it was
    // routinely denied.
    val multiplePhotoPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val remaining = (kMaxProductImages - productImages.size).coerceAtLeast(0)
        if (remaining == 0) {
            Toast.makeText(context, "الحد الأقصى $kMaxProductImages صور", Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        val picked = uris.map { it.toString() }.take(remaining)
        productImages = productImages + picked
        if (uris.size > remaining) {
            Toast.makeText(context, "تمت إضافة $remaining صورة فقط (الحد $kMaxProductImages)", Toast.LENGTH_SHORT).show()
        }
    }
    // The action that was waiting for the permission grant. The previous
    // implementation invoked onGranted() immediately, before the permission
    // dialog had even been answered, and never continued the action after the
    // grant landed.
    var pendingImagePickerAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val addProductMediaPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val action = pendingImagePickerAction
        pendingImagePickerAction = null
        if (perms.values.any { it }) {
            action?.invoke()
        } else {
            Toast.makeText(context, "إذن الوسائط مطلوب لاختيار الصور", Toast.LENGTH_SHORT).show()
        }
    }
    fun ensureAddProductMediaPermission(onGranted: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 33) {
            val hasImages = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            if (!hasImages) {
                pendingImagePickerAction = onGranted
                addProductMediaPermissionLauncher.launch(arrayOf(Manifest.permission.READ_MEDIA_IMAGES))
                return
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
    // Four sections, four steps. The previous counter only tracked two of
    // them while the header advertised "4 خطوات", so the progress ring could
    // never leave 3/3 and told the user nothing.
    val mediaDone = productImages.isNotEmpty()
    val detailsDone = title.isNotBlank() && (price.toDoubleOrNull() ?: 0.0) > 0.0
    val locationDone = geoLat != 0.0 || geoLng != 0.0 || geoAddress.isNotBlank()
    val contactDone = whatsappNumber.isNotBlank() && whatsappNumber != "+212"
    val filledSteps = listOf(mediaDone, detailsDone, locationDone, contactDone).count { it }
    val totalSteps = 4
    val titleError = remember { mutableStateOf<String?>(null) }
    val priceError = remember { mutableStateOf<String?>(null) }
    val stockError = remember { mutableStateOf<String?>(null) }
    val publishAttempted = remember { mutableStateOf(false) }
    fun tryPublish() {
        publishAttempted.value = true
        val p = price.toDoubleOrNull()
        val parsedStock = stock.toIntOrNull()
        titleError.value = when {
            title.isBlank() -> "اكتب اسم المنتج"
            title.length > 200 -> "اسم المنتج طويل جداً (200 حرف كحد أقصى)"
            else -> null
        }
        priceError.value = when {
            p == null -> "أدخل سعراً صحيحاً"
            p <= 0.0 -> "أدخل سعراً صحيحاً"
            p > 1_000_000.0 -> "السعر خارج النطاق المسموح"
            else -> null
        }
        stockError.value = when {
            parsedStock == null -> "أدخل كمية صحيحة"
            parsedStock < 0 -> "الكمية لا يمكن أن تكون سالبة"
            parsedStock > 100_000 -> "الكمية خارج النطاق المسموح"
            else -> null
        }
        when {
            titleError.value != null -> Toast.makeText(context, titleError.value!!, Toast.LENGTH_SHORT).show()
            priceError.value != null -> Toast.makeText(context, priceError.value!!, Toast.LENGTH_SHORT).show()
            stockError.value != null -> Toast.makeText(context, stockError.value!!, Toast.LENGTH_SHORT).show()
            // `p` is a local val, so the compiler can smart-cast it to a
            // non-null Double here because the null case was handled above.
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
            EditorSectionCard(number = "1", title = "صور المنتج", subtitle = "أول صورة هي الغلاف — حتى $kMaxProductImages صور") {
                val coverImage = productImages.firstOrNull()
                if (coverImage == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(170.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f), MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
                                )
                            )
                            .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                            .clickable { ensureAddProductMediaPermission { multiplePhotoPickerLauncher.launch("image/*") } },
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(60.dp)
                                    .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary)), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.AddPhotoAlternate, null, tint = Color.White, modifier = Modifier.size(28.dp))
                            }
                            Text("اضغط لإضافة صور", color = MaterialTheme.colorScheme.primary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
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
                                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp))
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
                            itemsIndexed(productImages, key = { _, uri -> uri }) { index, uri ->
                                Box(
                                    modifier = Modifier
                                        .size(72.dp)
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
                                        .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
                                        .clickable { ensureAddProductMediaPermission { multiplePhotoPickerLauncher.launch("image/*") } },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.Add, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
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
                        onValueChange = {
                            title = it
                            if (publishAttempted.value) titleError.value = null
                        },
                        label = "اسم المنتج *",
                        placeholder = "مثال: iPhone 15",
                        leadingIcon = Icons.Default.ShoppingBag,
                        isError = titleError.value != null,
                        errorText = titleError.value,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        GsTextField(
                            value = price,
                            onValueChange = {
                                // Only digits and one separator, so the
                                // numeric keyboard and the parser agree.
                                val filtered = it.filter { c -> c.isDigit() || c == '.' || c == ',' }
                                price = filtered.replace(',', '.')
                                if (publishAttempted.value) priceError.value = null
                            },
                            label = "السعر *",
                            leadingIcon = Icons.Default.AttachMoney,
                            isError = priceError.value != null,
                            errorText = priceError.value,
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
                                if (publishAttempted.value) stockError.value = null
                            },
                            label = "الكمية",
                            leadingIcon = Icons.Default.Inventory,
                            isError = stockError.value != null,
                            errorText = stockError.value,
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
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                            border = androidx.compose.foundation.BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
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
                                color = LocalAppColors.current.success, fontSize = 12.sp, fontWeight = FontWeight.Bold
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
                                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(11.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.LocalShipping, null, tint = Color.White, modifier = Modifier.size(20.dp))
                            }
                            Text("شركات التوصيل", color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                        Switch(
                            checked = useDelivery,
                            onCheckedChange = { useDelivery = it },
                            colors = SwitchDefaults.colors(checkedThumbColor = MaterialTheme.colorScheme.primary, checkedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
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
                                        .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else LocalAppColors.current.surfaceVariant)
                                        .border(1.5.dp, if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(12.dp))
                                        .clickable {
                                            selectedCompanies = if (selected) selectedCompanies - id else selectedCompanies + id
                                        }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier.size(38.dp)
                                            .background(
                                            if (selected) MaterialTheme.colorScheme.primary
                                            else LocalAppColors.current.surfaceHigh,
                                            CircleShape
                                        ),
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
                                        tint = if (selected) MaterialTheme.colorScheme.primary else LocalAppColors.current.onSurfaceMuted,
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
    val titleColor = LocalAppColors.current.onBackground
    val subtitleColor = LocalAppColors.current.onSurfaceMuted
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(LocalAppColors.current.background)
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
                Text("منتج جديد", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = titleColor)
                Text("4 خطوات سريعة للنشر", style = MaterialTheme.typography.labelSmall, color = subtitleColor)
            }
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(46.dp)) {
                CircularProgressIndicator(
                    progress = { filledSteps / 4f },
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = LocalAppColors.current.border,
                    strokeWidth = 4.dp
                )
                Text("$filledSteps/4", style = MaterialTheme.typography.labelSmall, color = titleColor, fontWeight = FontWeight.Bold)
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
                .height(56.dp),
            shape = MaterialTheme.shapes.medium,
            enabled = !isLoading
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                    strokeWidth = 2.5.dp
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        Icons.Default.RocketLaunch,
                        null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        "نشر المنتج في المتجر",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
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
                .clip(RoundedCornerShape(20.dp))
                .background(LocalAppColors.current.surface)
                .border(1.dp, LocalAppColors.current.border.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier.size(30.dp)
                        .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary)), CircleShape),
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
