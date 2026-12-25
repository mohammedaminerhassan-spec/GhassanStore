package com.ghassanstore.app.ui.screens
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import androidx.compose.ui.res.painterResource
import com.ghassanstore.app.data.database.ProductEntity
import com.ghassanstore.app.data.database.ReelEntity
import com.ghassanstore.app.ui.components.*
import com.ghassanstore.app.ui.theme.*
import com.ghassanstore.app.ui.viewmodel.ProductViewModel
import com.ghassanstore.app.ui.viewmodel.ReelViewModel
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContentManagementScreen(
    productViewModel: ProductViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel(),
    reelViewModel: ReelViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel(),
    onBack: () -> Unit,
    onNavigateToReelEditor: () -> Unit,
    initialOpenAddProduct: Boolean = false,
    onPublishSuccess: () -> Unit = {},
    onNavigateToAddProduct: () -> Unit = {},
    onOpenProduct: (String) -> Unit = {},
    onOpenReelTracking: ((String) -> Unit)? = null
) {
    val sessionUser by productViewModel.currentUser.collectAsStateWithLifecycle()
    val merchantProducts by productViewModel.merchantProducts.collectAsStateWithLifecycle()
    val merchantReels by reelViewModel.merchantReels.collectAsStateWithLifecycle()
    val myId = sessionUser?.id.orEmpty()
    LaunchedEffect(myId) {
        if (myId.isBlank()) {
            productViewModel.loadMerchantProducts("")
            reelViewModel.clearMerchantReels()
        } else {
            productViewModel.loadMerchantProducts(myId)
            reelViewModel.loadReelsByMerchant(myId)
        }
    }
    val products = remember(merchantProducts, myId) {
        if (myId.isBlank()) emptyList() else merchantProducts.filter { it.merchantId == myId }
    }
    val reels = remember(merchantReels, myId) {
        if (myId.isBlank()) emptyList() else merchantReels.filter { it.merchantId == myId }
    }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val visibleProducts = remember(products, searchQuery) {
        if (searchQuery.isBlank()) products
        else products.filter { it.title.contains(searchQuery, ignoreCase = true) }
    }
    val visibleReels = remember(reels, searchQuery) {
        if (searchQuery.isBlank()) reels
        else reels.filter { it.description.contains(searchQuery, ignoreCase = true) }
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    var editingProduct by remember { mutableStateOf<ProductEntity?>(null) }
    var pendingDeleteProduct by remember { mutableStateOf<ProductEntity?>(null) }
    var pendingDeleteReel by remember { mutableStateOf<ReelEntity?>(null) }
    var showAddProductSheet by rememberSaveable { mutableStateOf(false) }
    val animProgress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        animProgress.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 200f))
    }
    LaunchedEffect(initialOpenAddProduct) {
        if (initialOpenAddProduct) {
            onNavigateToAddProduct()
        }
    }
    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Storefront, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                        Text("إدارة المحتوى", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = LocalAppColors.current.onBackground)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = LocalAppColors.current.onBackground)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalAppColors.current.background)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(AppSpacing.sm))
            Row(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(AppRadius.pill)).background(LocalAppColors.current.surfaceVariant).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf("المنتجات (${products.size})", "الريلز (${reels.size})").forEachIndexed { i, label ->
                    val isSelected = selectedTab == i
                    Box(
                        modifier = Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(AppRadius.pill)).then(
                            if (isSelected) Modifier.background(MaterialTheme.colorScheme.primary)
                            else Modifier.background(Color.Transparent)
                        ).clickable { selectedTab = i },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) MaterialTheme.colorScheme.onPrimary else LocalAppColors.current.onSurfaceMuted)
                    }
                }
            }
            Spacer(Modifier.height(AppSpacing.md))
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("ابحث في محتواك…", style = MaterialTheme.typography.bodyMedium, color = LocalAppColors.current.onSurfaceMuted) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = "بحث", tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(20.dp)) },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "مسح البحث")
                        }
                    }
                } else null,
                singleLine = true,
                shape = RoundedCornerShape(AppRadius.md),
                colors = com.ghassanstore.app.ui.components.gsTextFieldColors()
            )
            Spacer(Modifier.height(AppSpacing.md))
            if (selectedTab == 0) {
                ProductsList(products = visibleProducts,
                    onEdit = { editingProduct = it },
                    onDelete = { product -> pendingDeleteProduct = product },
                    onAdd = { showAddProductSheet = true },
                    onOpenProduct = onOpenProduct,
                    hasAnyProducts = products.isNotEmpty(),
                    animProgress = { animProgress.value })
            } else {
                ReelsList(reels = visibleReels,
                    onDelete = { reel -> pendingDeleteReel = reel },
                    onAddReel = onNavigateToReelEditor,
                    onOpenReelTracking = onOpenReelTracking,
                    hasSearchQuery = searchQuery.isNotBlank(),
                    animProgress = { animProgress.value })
            }
        }
    }
    pendingDeleteProduct?.let { product ->
        AlertDialog(
            onDismissRequest = { pendingDeleteProduct = null },
            containerColor = LocalAppColors.current.surface,
            shape = RoundedCornerShape(AppRadius.lg),
            icon = { Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("حذف المنتج", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = LocalAppColors.current.onBackground) },
            text = { Text("هل تريد حذف «${product.title}» نهائياً؟ لا يمكن التراجع.", style = MaterialTheme.typography.bodySmall, color = LocalAppColors.current.onSurfaceMuted) },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteProduct = null
                        productViewModel.deleteProduct(product.id) { ok ->
                            Toast.makeText(context, if (ok) "تم حذف المنتج" else "تعذر حذف المنتج — تحقق من الاتصال", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    shape = RoundedCornerShape(AppRadius.sm)
                ) { Text("حذف", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingDeleteProduct = null }, shape = RoundedCornerShape(AppRadius.sm)) {
                    Text("إلغاء")
                }
            }
        )
    }
    pendingDeleteReel?.let { reel ->
        AlertDialog(
            onDismissRequest = { pendingDeleteReel = null },
            containerColor = LocalAppColors.current.surface,
            shape = RoundedCornerShape(AppRadius.lg),
            icon = { Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("حذف الريلز", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = LocalAppColors.current.onBackground) },
            text = { Text("هل تريد حذف هذا الريلز نهائياً؟ لا يمكن التراجع.", style = MaterialTheme.typography.bodySmall, color = LocalAppColors.current.onSurfaceMuted) },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteReel = null
                        reelViewModel.softDeleteReel(reel.id) { ok ->
                            Toast.makeText(context, if (ok) "تم حذف الريل" else "تعذر حذف الريل — تحقق من الاتصال", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    shape = RoundedCornerShape(AppRadius.sm)
                ) { Text("حذف", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingDeleteReel = null }, shape = RoundedCornerShape(AppRadius.sm)) {
                    Text("إلغاء")
                }
            }
        )
    }
    if (showAddProductSheet) {
        SimpleAddProductSheet(
            productViewModel = productViewModel,
            onDismiss = { showAddProductSheet = false },
            onNavigateToReelEditor = onNavigateToReelEditor
        )
    }
    editingProduct?.let { product ->
        EditProductDialog(
            product = product,
            onDismiss = { editingProduct = null },
            onSave = { updated ->
                productViewModel.updateProduct(updated) { ok ->
                    if (ok) {
                        editingProduct = null
                        Toast.makeText(context, "تم تحديث المنتج", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "تعذر تحديث المنتج — تحقق من الاتصال", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }
}
@Composable
private fun ProductsList(
    products: List<ProductEntity>,
    onEdit: (ProductEntity) -> Unit,
    onDelete: (ProductEntity) -> Unit,
    onAdd: () -> Unit,
    onOpenProduct: (String) -> Unit = {},
    hasAnyProducts: Boolean = true,
    animProgress: () -> Float
) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            com.ghassanstore.app.ui.components.PrimaryButton(
                text = "إضافة منتج جديد",
                icon = Icons.Default.Add,
                modifier = Modifier.fillMaxWidth(),
                onClick = onAdd
            )
        }
        if (products.isEmpty()) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Inventory2, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(40.dp))
                    Text(
                        text = if (hasAnyProducts) "لا توجد نتائج مطابقة للبحث" else "لا توجد منتجات بعد",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalAppColors.current.onSurfaceMuted
                    )
                }
            }
        }
        items(products, key = { it.id }) { product ->
            ProductManagementCard(product = product, onEdit = { onEdit(product) }, onDelete = { onDelete(product) }, onOpen = { onOpenProduct(product.id) }, animProgress = animProgress)
        }
        item { Spacer(Modifier.height(AppSpacing.xxl)) }
    }
}
@Composable
private fun ProductManagementCard(product: ProductEntity, onEdit: () -> Unit, onDelete: () -> Unit, onOpen: () -> Unit = {}, animProgress: () -> Float) {
    val displayImage = remember(product.logoUri, product.imagesUris) {
        val raw = when {
            product.logoUri.isNotBlank() && product.logoUri != "default_logo" && product.logoUri != "placeholder" -> product.logoUri
            product.imagesUris.isNotBlank() -> product.imagesUris.split(",").firstOrNull()?.trim() ?: ""
            else -> ""
        }
        if (raw.isBlank()) "" else com.ghassanstore.app.core.util.MediaUtils.resolveMediaUrl(raw)
    }
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(AppRadius.md))
            .graphicsLayer { val a = animProgress(); alpha = a; translationY = (1f - a) * 30f },
        shape = RoundedCornerShape(AppRadius.md),
        colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surface)
    ) {
        Row(modifier = Modifier.padding(AppSpacing.lg), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppSpacing.md)) {
            if (displayImage.isNotBlank()) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current).data(displayImage).crossfade(true).size(192, 192).build(),
                    placeholder = painterResource(id = com.ghassanstore.app.R.drawable.ic_image_placeholder),
                    error = painterResource(id = com.ghassanstore.app.R.drawable.ic_image_placeholder),
                    contentDescription = product.title, modifier = Modifier.size(64.dp).clip(RoundedCornerShape(AppRadius.sm)), contentScale = ContentScale.Crop)
            } else {
                Box(modifier = Modifier.size(64.dp).clip(RoundedCornerShape(AppRadius.sm)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Inventory, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(product.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = LocalAppColors.current.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(formatPrice(product.price, product.currency), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                Text(
                    text = "${product.category} · المخزون: ${product.quantity}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (product.quantity == 0) MaterialTheme.colorScheme.error else LocalAppColors.current.onSurfaceMuted
                )
                if (!product.isVisible || product.moderationStatus != "approved") {
                    val statusLabel = when (product.moderationStatus) {
                        "pending" -> "قيد المراجعة"
                        "rejected" -> "مرفوض — يحتاج إلى تعديل"
                        else -> "غير منشور"
                    }
                    val rejected = product.moderationStatus == "rejected"
                    Surface(
                        shape = RoundedCornerShape(AppRadius.pill),
                        color = if (rejected) MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
                            else MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.padding(top = AppSpacing.xs)
                    ) {
                        Text(
                            statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (rejected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = AppSpacing.sm, vertical = 2.dp)
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(modifier = Modifier.size(48.dp), onClick = onEdit) { Icon(Icons.Default.Edit, contentDescription = "تعديل", tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(20.dp)) }
                IconButton(modifier = Modifier.size(48.dp), onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "حذف", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp)) }
            }
        }
    }
}
@Composable
private fun ReelsList(
    reels: List<ReelEntity>,
    onDelete: (ReelEntity) -> Unit,
    onAddReel: () -> Unit = {},
    onOpenReelTracking: ((String) -> Unit)? = null,
    hasSearchQuery: Boolean = false,
    animProgress: () -> Float
) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            com.ghassanstore.app.ui.components.PrimaryButton(
                text = "إنشاء ريلز جديد",
                icon = Icons.Default.VideoCall,
                modifier = Modifier.fillMaxWidth(),
                onClick = onAddReel
            )
        }
        if (reels.isEmpty()) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier.size(72.dp).clip(androidx.compose.foundation.shape.CircleShape).background(LocalAppColors.current.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(36.dp))
                    }
                    Text(
                        text = if (hasSearchQuery) "لا توجد نتائج مطابقة للبحث" else "لا توجد ريلز بعد",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalAppColors.current.onSurfaceMuted
                    )
                    if (!hasSearchQuery) {
                        Text(
                            text = "أنشئ أول ريلز من الزر أعلاه",
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalAppColors.current.onSurfaceMuted
                        )
                    }
                }
            }
        }
        items(reels, key = { it.id }) { reel ->
            ReelManagementCard(
                reel = reel,
                onDelete = { onDelete(reel) },
                onOpen = onOpenReelTracking?.let { open -> { open(reel.id) } },
                animProgress = animProgress
            )
        }
        item { Spacer(Modifier.height(AppSpacing.xxl)) }
    }
}
@Composable
private fun ReelManagementCard(reel: ReelEntity, onDelete: () -> Unit, onOpen: (() -> Unit)? = null, animProgress: () -> Float) {
    Card(
        onClick = onOpen ?: {},
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(AppRadius.md))
            .graphicsLayer { val a = animProgress(); alpha = a; translationY = (1f - a) * 30f },
        shape = RoundedCornerShape(AppRadius.md),
        colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surface)
    ) {
        Row(modifier = Modifier.padding(AppSpacing.lg), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppSpacing.md)) {
            Box(modifier = Modifier.size(64.dp).clip(RoundedCornerShape(AppRadius.sm)).background(LocalAppColors.current.surfaceVariant), contentAlignment = Alignment.Center) {
                if (reel.thumbnailUri.isNotBlank()) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current).data(reel.thumbnailUri).crossfade(true).size(192, 192).build(),
                        placeholder = painterResource(id = com.ghassanstore.app.R.drawable.ic_image_placeholder),
                        error = painterResource(id = com.ghassanstore.app.R.drawable.ic_image_placeholder),
                        contentDescription = "صورة الريل المصغّرة", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    reel.description.ifBlank { "ريلز بدون وصف" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (reel.description.isBlank()) LocalAppColors.current.onSurfaceMuted else LocalAppColors.current.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Icon(Icons.Default.Visibility, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(16.dp))
                        Text("${reel.viewsCount}", style = MaterialTheme.typography.labelSmall, color = LocalAppColors.current.onSurfaceMuted)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Icon(Icons.Default.Favorite, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(16.dp))
                        Text("${reel.likesCount}", style = MaterialTheme.typography.labelSmall, color = LocalAppColors.current.onSurfaceMuted)
                    }
                }
            }
            IconButton(modifier = Modifier.size(48.dp), onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "حذف", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp)) }
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SimpleAddProductSheet(
    productViewModel: ProductViewModel,
    onDismiss: () -> Unit,
    onNavigateToReelEditor: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by rememberSaveable { mutableStateOf("") }
    var price by rememberSaveable { mutableStateOf("") }
    var stock by rememberSaveable { mutableStateOf("10") }
    var category by rememberSaveable { mutableStateOf("إلكترونيات") }
    var currency by rememberSaveable { mutableStateOf("MAD") }
    var description by rememberSaveable { mutableStateOf("") }
    val sessionUser by productViewModel.currentUser.collectAsStateWithLifecycle()
    var whatsappNumber by rememberSaveable(sessionUser?.id) {
        mutableStateOf(sessionUser?.phone?.takeIf { it.isNotBlank() } ?: "+212")
    }
    var isSubmitting by remember { mutableStateOf(false) }
    var categoryExpanded by rememberSaveable { mutableStateOf(false) }
    var currencyExpanded by rememberSaveable { mutableStateOf(false) }
    var productImages by rememberSaveable(stateSaver = listSaver<List<String>, String>(save = { it }, restore = { it })) { mutableStateOf(listOf<String>()) }
    val multiplePhotoPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val copied = uris.map { uri ->
                    com.ghassanstore.app.data.media.MediaStorage.copyUriToPersistent(context, uri, "product_img")
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    productImages = (productImages + copied).distinct()
                }
            }
        }
    }
    val categories = listOf("إلكترونيات", "سيارات", "ملابس", "منازل", "هواتف", "حواسيب", "ساعات", "عقارات", "أدوات", "صحة وجمال", "رياضة", "كتب", "ألعاب", "خدمات", "أخرى")
    val currencies = listOf("MAD", "USD", "EUR", "GBP", "SAR")
    ModalBottomSheet(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        containerColor = LocalAppColors.current.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = LocalAppColors.current.borderBright) }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = AppSpacing.lg).padding(bottom = AppSpacing.xxxl),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.md)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("إضافة منتج جديد", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, color = LocalAppColors.current.onBackground, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "إغلاق", tint = LocalAppColors.current.onSurfaceMuted)
                }
            }
            GsTextField(value = title, onValueChange = { title = it }, label = "اسم المنتج *", placeholder = "مثال: iPhone 15", leadingIcon = Icons.Default.ShoppingBag, modifier = Modifier.fillMaxWidth())
            ExposedDropdownMenuBox(expanded = categoryExpanded, onExpandedChange = { categoryExpanded = it }) {
                OutlinedTextField(value = category, onValueChange = {}, readOnly = true, label = { Text("الفئة") }, leadingIcon = { Icon(Icons.Default.Category, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = categoryExpanded) }, modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable), shape = RoundedCornerShape(AppRadius.md), colors = gsTextFieldColors())
                ExposedDropdownMenu(expanded = categoryExpanded, onDismissRequest = { categoryExpanded = false }, containerColor = LocalAppColors.current.surfaceHigh) {
                    categories.forEach { cat -> DropdownMenuItem(text = { Text(cat, color = LocalAppColors.current.onBackground) }, onClick = { category = cat; categoryExpanded = false }) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm), modifier = Modifier.fillMaxWidth()) {
                GsTextField(value = price, onValueChange = { price = it }, label = "السعر *", leadingIcon = Icons.Default.AttachMoney, modifier = Modifier.weight(1f))
                ExposedDropdownMenuBox(expanded = currencyExpanded, onExpandedChange = { currencyExpanded = it }, modifier = Modifier.width(110.dp)) {
                    OutlinedTextField(value = currency, onValueChange = {}, readOnly = true, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = currencyExpanded) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable), shape = RoundedCornerShape(AppRadius.md), colors = gsTextFieldColors())
                    ExposedDropdownMenu(expanded = currencyExpanded, onDismissRequest = { currencyExpanded = false }, containerColor = LocalAppColors.current.surfaceHigh) {
                        currencies.forEach { curr -> DropdownMenuItem(text = { Text(curr, color = LocalAppColors.current.onBackground) }, onClick = { currency = curr; currencyExpanded = false }) }
                    }
                }
            }
            GsTextField(value = stock, onValueChange = { stock = it }, label = "الكمية المتاحة", leadingIcon = Icons.Default.Inventory, modifier = Modifier.fillMaxWidth())
            GsTextField(value = whatsappNumber, onValueChange = { whatsappNumber = it }, label = "رقم واتساب للطلبات", placeholder = "+2126XXXXXXXX", leadingIcon = Icons.Default.Phone, modifier = Modifier.fillMaxWidth())
            GsTextField(value = description, onValueChange = { description = it }, label = "الوصف التسويقي", placeholder = "اكتب وصفاً جذاباً...", modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp), singleLine = false)
            Text("صور المنتج", style = MaterialTheme.typography.titleSmall, color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold)
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.md)) {
                item {
                    Box(modifier = Modifier.size(100.dp).clip(RoundedCornerShape(AppRadius.md)).background(LocalAppColors.current.surface).border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(AppRadius.md))
                        .clickable { multiplePhotoPickerLauncher.launch("image/*") }, contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("إضافة صورة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                items(productImages.size, key = { index -> "${productImages[index]}#$index" }) { index ->
                    Box(modifier = Modifier.size(100.dp).clip(RoundedCornerShape(AppRadius.md)).background(LocalAppColors.current.surfaceVariant)) {
                        AsyncImage(model = com.ghassanstore.app.core.util.MediaUtils.resolveMediaUrl(productImages[index]), contentDescription = "Image $index", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        IconButton(onClick = { productImages = productImages.toMutableList().also { it.removeAt(index) } }, modifier = Modifier.align(Alignment.TopEnd).size(48.dp)) {
                            Box(modifier = Modifier.size(32.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            com.ghassanstore.app.ui.components.PrimaryButton(
                text = "نشر المنتج في المتجر",
                icon = Icons.Default.Publish,
                isLoading = isSubmitting,
                enabled = !isSubmitting,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    if (isSubmitting) return@PrimaryButton
                    val p = price.toDoubleOrNull()
                    when {
                        title.isBlank() -> Toast.makeText(context, "اكتب اسم المنتج", Toast.LENGTH_SHORT).show()
                        p == null || p <= 0 -> Toast.makeText(context, "أدخل سعراً صحيحاً", Toast.LENGTH_SHORT).show()
                        else -> {
                            isSubmitting = true
                            productViewModel.addProduct(title, description, category, stock.toIntOrNull() ?: 10, p, currency, productImages.firstOrNull() ?: "", productImages.joinToString(","), "", whatsappNumber) { result ->
                                isSubmitting = false
                                when {
                                    result.acceptedByServer && result.isVisible && result.moderationStatus == "approved" -> {
                                        Toast.makeText(context, "تم نشر المنتج بنجاح", Toast.LENGTH_SHORT).show()
                                        onDismiss()
                                    }
                                    result.acceptedByServer && result.moderationStatus == "pending" -> {
                                        Toast.makeText(context, "تم إرسال المنتج للمراجعة، وسيظهر بعد الموافقة", Toast.LENGTH_LONG).show()
                                        onDismiss()
                                    }
                                    result.savedLocally -> {
                                        Toast.makeText(context, "تم الحفظ محلياً — سيُنشر عند توفر الاتصال", Toast.LENGTH_LONG).show()
                                        onDismiss()
                                    }
                                    else ->
                                        Toast.makeText(context, "تعذر إرسال المنتج", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                }
            )
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("إلغاء", color = LocalAppColors.current.onSurfaceMuted) }
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditProductDialog(
    product: ProductEntity,
    onDismiss: () -> Unit,
    onSave: (ProductEntity) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(product.title) }
    var price by remember { mutableStateOf(product.price.toString()) }
    var stock by remember { mutableStateOf(product.quantity.toString()) }
    var description by remember { mutableStateOf(product.description) }
    var editError by remember { mutableStateOf<String?>(null) }
    var productImages by remember {
        mutableStateOf(
            if (product.imagesUris.isNotBlank()) product.imagesUris.split(",")
            else if (product.logoUri.isNotBlank() && product.logoUri != "default_logo") listOf(product.logoUri)
            else listOf()
        )
    }
    val multiplePhotoPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val copied = uris.map { uri ->
                    com.ghassanstore.app.data.media.MediaStorage.copyUriToPersistent(context, uri, "product_img")
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    productImages = (productImages + copied).distinct()
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LocalAppColors.current.surface,
        shape = RoundedCornerShape(AppRadius.lg),
        title = { Text("تعديل المنتج", style = MaterialTheme.typography.titleMedium, color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).imePadding(),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                GsTextField(value = title, onValueChange = { title = it }, label = "اسم المنتج", modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                    GsTextField(value = price, onValueChange = { price = it }, label = "السعر", modifier = Modifier.weight(1f))
                    GsTextField(value = stock, onValueChange = { stock = it }, label = "الكمية", modifier = Modifier.weight(1f))
                }
                GsTextField(value = description, onValueChange = { description = it }, label = "الوصف", modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp), singleLine = false)
                Text("صور المنتج", style = MaterialTheme.typography.titleSmall, color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold)
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.md)) {
                    item {
                        Box(modifier = Modifier.size(96.dp).clip(RoundedCornerShape(AppRadius.sm)).background(LocalAppColors.current.surfaceHigh).border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(AppRadius.sm))
                            .clickable { multiplePhotoPickerLauncher.launch("image/*") }, contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    items(productImages.size, key = { index -> "${productImages[index]}#$index" }) { index ->
                        Box(modifier = Modifier.size(96.dp).clip(RoundedCornerShape(AppRadius.sm)).background(LocalAppColors.current.surfaceVariant)) {
                            AsyncImage(model = com.ghassanstore.app.core.util.MediaUtils.resolveMediaUrl(productImages[index]), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            IconButton(onClick = { productImages = productImages.toMutableList().also { it.removeAt(index) } }, modifier = Modifier.align(Alignment.TopEnd).size(48.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape)) {
                                Icon(Icons.Default.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }
                editError?.let { errorText ->
                    Text(errorText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val parsedPrice = price.toDoubleOrNull()
                val parsedStock = stock.toIntOrNull()
                val hadImages = product.imagesUris.isNotBlank() ||
                    (product.logoUri.isNotBlank() && product.logoUri != "default_logo")
                editError = when {
                    title.isBlank() -> "اسم المنتج مطلوب"
                    parsedPrice == null || parsedPrice <= 0 -> "أدخل سعراً صحيحاً أكبر من صفر"
                    parsedStock == null || parsedStock < 0 -> "أدخل كمية صحيحة (0 أو أكثر)"
                    hadImages && productImages.isEmpty() -> "لا يمكن حذف جميع الصور — أضف صورة واحدة على الأقل أو ألغِ الحذف"
                    else -> null
                }
                if (editError == null) {
                    onSave(product.copy(title = title.trim(), price = parsedPrice!!, quantity = parsedStock!!, description = description, imagesUris = productImages.joinToString(","), logoUri = productImages.firstOrNull() ?: ""))
                }
            }, shape = RoundedCornerShape(AppRadius.sm), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)) { Text("حفظ") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء", color = LocalAppColors.current.onSurfaceMuted) } }
    )
}
