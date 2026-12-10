package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.example.core.localization.Localization
import com.example.core.util.MediaUtils
import com.example.data.database.ProductEntity
import com.example.ui.theme.LocalAppColors
import com.example.ui.components.rememberThumbRequest
import com.example.ui.components.formatPrice
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ProductViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class CatalogCategoryDef(
    val name: String,
    val icon: ImageVector,
    val color: Color
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesBrowserScreen(
    productViewModel: ProductViewModel = hiltViewModel(),
    authViewModel: AuthViewModel = hiltViewModel(),
    onBack: () -> Unit = {},
    onProductClick: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val localProducts by productViewModel.products.collectAsStateWithLifecycle()
    val colors = LocalAppColors.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    var selectedCategory by remember { mutableStateOf("الكل") }
    var searchQuery by remember { mutableStateOf("") }
    var remoteProducts by remember { mutableStateOf<List<ProductEntity>>(emptyList()) }
    var nextCursor by remember { mutableStateOf<String?>(null) }
    var isFetching by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }

    val baseCategories = remember {
        listOf(
            CatalogCategoryDef("الكل", Icons.Default.Apps, Color(0xFF6366F1)),
            CatalogCategoryDef("سيارات", Icons.Default.DirectionsCar, Color(0xFF8B5CF6)),
            CatalogCategoryDef("دراجات", Icons.Default.TwoWheeler, Color(0xFF7C3AED)),
            CatalogCategoryDef("عقارات", Icons.Default.Apartment, Color(0xFFF59E0B)),
            CatalogCategoryDef("منازل", Icons.Default.Home, Color(0xFFD97706)),
            CatalogCategoryDef("أثاث", Icons.Default.Chair, Color(0xFFB45309)),
            CatalogCategoryDef("ديكور", Icons.Default.Weekend, Color(0xFFCA8A04)),
            CatalogCategoryDef("هواتف", Icons.Default.PhoneAndroid, Color(0xFF0EA5E9)),
            CatalogCategoryDef("حواسيب", Icons.Default.LaptopMac, Color(0xFF2563EB)),
            CatalogCategoryDef("إلكترونيات", Icons.Default.Devices, Color(0xFF3B82F6)),
            CatalogCategoryDef("كاميرات", Icons.Default.PhotoCamera, Color(0xFF0284C7)),
            CatalogCategoryDef("سماعات", Icons.Default.Headphones, Color(0xFF4F46E5)),
            CatalogCategoryDef("ساعات", Icons.Default.Watch, Color(0xFFEC4899)),
            CatalogCategoryDef("مجوهرات", Icons.Default.Diamond, Color(0xFFF43F5E)),
            CatalogCategoryDef("ملابس رجالية", Icons.Default.Man, Color(0xFF10B981)),
            CatalogCategoryDef("ملابس نسائية", Icons.Default.Woman, Color(0xFFDB2777)),
            CatalogCategoryDef("ملابس أطفال", Icons.Default.ChildFriendly, Color(0xFF06B6D4)),
            CatalogCategoryDef("أحذية", Icons.Default.IceSkating, Color(0xFF14B8A6)),
            CatalogCategoryDef("حقائب", Icons.Default.WorkOutline, Color(0xFF0D9488)),
            CatalogCategoryDef("جمال وعطور", Icons.Default.Spa, Color(0xFFE11D48)),
            CatalogCategoryDef("عناية بالبشرة", Icons.Default.FaceRetouchingNatural, Color(0xFFF472B6)),
            CatalogCategoryDef("صحة ولياقة", Icons.Default.HealthAndSafety, Color(0xFF16A34A)),
            CatalogCategoryDef("رياضة", Icons.Default.FitnessCenter, Color(0xFF22C55E)),
            CatalogCategoryDef("ألعاب فيديو", Icons.Default.SportsEsports, Color(0xFFA855F7)),
            CatalogCategoryDef("كتب وقرطاسية", Icons.Default.Book, Color(0xFF0369A1)),
            CatalogCategoryDef("أدوات منزلية", Icons.Default.CleaningServices, Color(0xFFEA580C)),
            CatalogCategoryDef("مطبخ", Icons.Default.Kitchen, Color(0xFFDC2626)),
            CatalogCategoryDef("أجهزة كهرومنزلية", Icons.Default.LocalLaundryService, Color(0xFF2563EB)),
            CatalogCategoryDef("مستلزمات أطفال", Icons.Default.ChildCare, Color(0xFF0891B2)),
            CatalogCategoryDef("حيوانات أليفة", Icons.Default.Pets, Color(0xFF84CC16)),
            CatalogCategoryDef("بناء وأدوات", Icons.Default.Handyman, Color(0xFF64748B)),
            CatalogCategoryDef("منتجات غذائية", Icons.Default.Restaurant, Color(0xFF65A30D)),
            CatalogCategoryDef("تحف وهدايا", Icons.Default.CardGiftcard, Color(0xFF9333EA)),
            CatalogCategoryDef("خدمات", Icons.Default.Build, Color(0xFF475569)),
            CatalogCategoryDef("أخرى", Icons.Default.Category, Color(0xFF6D28D9))
        )
    }

    val allCategories = remember(localProducts, baseCategories) {
        val known = baseCategories.map { it.name }.toSet()
        val extra = localProducts
            .map { it.category.trim() }
            .filter { it.isNotEmpty() && it !in known }
            .distinct()
            .mapIndexed { idx, name ->
                val palette = listOf(Color(0xFF0D9488), Color(0xFF2563EB), Color(0xFF9333EA), Color(0xFFCA8A04))
                CatalogCategoryDef(name, Icons.Default.LocalOffer, palette[idx % palette.size])
            }
        baseCategories + extra
    }

    LaunchedEffect(selectedCategory, searchQuery) {
        delay(if (searchQuery.isBlank()) 50L else 280L)
        isFetching = true
        val (fetched, cursor) = productViewModel.fetchCatalogProducts(
            category = selectedCategory,
            search = searchQuery,
            cursor = null
        )
        remoteProducts = fetched
        nextCursor = cursor
        isFetching = false
    }

    val displayedProducts = remember(remoteProducts, localProducts, selectedCategory, searchQuery) {
        val cleanQuery = searchQuery.trim().lowercase()
        val localMatches = localProducts.filter { p ->
            val catMatch = selectedCategory == "الكل" || p.category.trim().equals(selectedCategory, ignoreCase = true)
            val qMatch = cleanQuery.isEmpty() ||
                p.title.lowercase().contains(cleanQuery) ||
                p.description.lowercase().contains(cleanQuery) ||
                p.merchantName.lowercase().contains(cleanQuery) ||
                p.category.lowercase().contains(cleanQuery)
            catMatch && qMatch
        }
        val byId = LinkedHashMap<String, ProductEntity>()
        remoteProducts.forEach { byId[it.id] = it }
        localMatches.forEach { if (!byId.containsKey(it.id)) byId[it.id] = it }
        byId.values.toList()
    }

    Scaffold(
        topBar = {
            Surface(
                color = colors.surface,
                shadowElevation = 2.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = Localization.getString("back_label", lang),
                                tint = colors.onSurface
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = Localization.getString("catalog_title", lang),
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                color = colors.onSurface
                            )
                            Text(
                                text = "$selectedCategory • ${displayedProducts.size}",
                                fontSize = 12.sp,
                                color = colors.onSurfaceMuted
                            )
                        }
                        if (isFetching) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .padding(end = 14.dp)
                                    .size(20.dp),
                                strokeWidth = 2.dp
                            )
                        }
                    }

                    // Professional Search Bar
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp)
                            .padding(bottom = 10.dp),
                        placeholder = {
                            Text(
                                Localization.getString("catalog_search_hint", lang),
                                fontSize = 13.sp,
                                color = colors.onSurfaceMuted
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = null,
                                        tint = colors.onSurfaceMuted
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = colors.surfaceVariant.copy(alpha = 0.55f),
                            unfocusedContainerColor = colors.surfaceVariant.copy(alpha = 0.45f),
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = colors.border
                        )
                    )

                    // VS Code-style Horizontal Tab Bar for Categories
                    HorizontalDivider(color = colors.border, thickness = 1.dp)
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.background.copy(alpha = 0.6f))
                    ) {
                        itemsIndexed(allCategories, key = { _, item -> item.name }) { index, cat ->
                            val isSelected = selectedCategory == cat.name
                            Row(
                                modifier = Modifier
                                    .height(48.dp)
                                    .background(if (isSelected) colors.surface else Color.Transparent)
                                    .clickable { selectedCategory = cat.name },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxHeight(),
                                    verticalArrangement = Arrangement.SpaceBetween
                                ) {
                                    // Top active accent bar like VS Code active editor tab
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(2.dp)
                                            .background(if (isSelected) cat.color else Color.Transparent)
                                    )
                                    Row(
                                        modifier = Modifier
                                            .padding(horizontal = 14.dp)
                                            .weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                                    ) {
                                        Icon(
                                            imageVector = cat.icon,
                                            contentDescription = cat.name,
                                            tint = if (isSelected) cat.color else colors.onSurfaceMuted,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = cat.name,
                                            fontSize = 12.5.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isSelected) colors.onSurface else colors.onSurfaceMuted,
                                            maxLines = 1
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(1.dp)
                                            .background(if (isSelected) Color.Transparent else colors.border)
                                    )
                                }
                                if (index < allCategories.lastIndex) {
                                    VerticalDivider(
                                        modifier = Modifier.fillMaxHeight(),
                                        thickness = 1.dp,
                                        color = colors.border.copy(alpha = 0.65f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        containerColor = colors.background
    ) { innerPadding ->
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (displayedProducts.isEmpty() && !isFetching) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.SearchOff,
                        contentDescription = null,
                        tint = colors.onSurfaceMuted.copy(alpha = 0.6f),
                        modifier = Modifier.size(54.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = Localization.getString("catalog_empty_title", lang),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = Localization.getString("catalog_empty_subtitle", lang),
                        fontSize = 12.sp,
                        color = colors.onSurfaceMuted,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(displayedProducts, key = { it.id }) { product ->
                        CatalogProductCard(
                            product = product,
                            onClick = { onProductClick(product.id) }
                        )
                    }
                    if (nextCursor != null) {
                        item(span = { GridItemSpan(2) }) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                OutlinedButton(
                                    enabled = !isLoadingMore,
                                    onClick = {
                                        val cursor = nextCursor ?: return@OutlinedButton
                                        // Capture the filter at click time: reading
                                        // live state inside the coroutine let a
                                        // mid-flight category switch append
                                        // old-cursor results into the new list.
                                        val catAtClick = selectedCategory
                                        val queryAtClick = searchQuery
                                        isLoadingMore = true
                                        scope.launch {
                                            try {
                                                val (moreItems, newCursor) = productViewModel.fetchCatalogProducts(
                                                    category = catAtClick,
                                                    search = queryAtClick,
                                                    cursor = cursor
                                                )
                                                if (selectedCategory == catAtClick && searchQuery == queryAtClick) {
                                                    remoteProducts = (remoteProducts + moreItems).distinctBy { it.id }
                                                    nextCursor = newCursor
                                                }
                                            } catch (e: kotlinx.coroutines.CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                // Keep cursor/rows; the button stays usable.
                                            } finally {
                                                isLoadingMore = false
                                            }
                                        }
                                    }
                                ) {
                                    if (isLoadingMore) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text(Localization.getString("load_more", lang))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogProductCard(
    product: ProductEntity,
    onClick: () -> Unit
) {
    val colors = LocalAppColors.current
    val imageUrl = remember(product.logoUri, product.imagesUris) {
        val firstExtra = product.imagesUris
            .split(",")
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && it != "default_logo" }
        val chosen = if (product.logoUri.isNotBlank() && product.logoUri != "default_logo") {
            product.logoUri
        } else {
            firstExtra.orEmpty()
        }
        MediaUtils.resolveMediaUrl(chosen)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(126.dp)
                    .background(colors.surfaceVariant)
            ) {
                if (imageUrl.isNotBlank()) {
                    AsyncImage(
                        model = rememberThumbRequest(imageUrl, 480),
                        contentDescription = product.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.ShoppingBag,
                            contentDescription = null,
                            tint = colors.onSurfaceMuted.copy(alpha = 0.45f),
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
                if (product.category.isNotBlank()) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp),
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Black.copy(alpha = 0.58f)
                    ) {
                        Text(
                            text = product.category,
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = product.title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 17.sp
                )
                if (product.merchantName.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Storefront,
                            contentDescription = null,
                            tint = colors.onSurfaceMuted,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = product.merchantName,
                            fontSize = 11.sp,
                            color = colors.onSurfaceMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = formatPrice(product.price, product.currency),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (product.quantity <= 0) {
                        Text(
                            text = "نفد",
                            fontSize = 10.sp,
                            color = Color(0xFFEF4444),
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
