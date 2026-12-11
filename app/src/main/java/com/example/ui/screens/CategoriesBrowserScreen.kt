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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.clip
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
import com.example.ui.components.shimmerEffect
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ProductViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesBrowserScreen(
    productViewModel: ProductViewModel = hiltViewModel(),
    authViewModel: AuthViewModel = hiltViewModel(),
    shopViewModel: com.example.ui.viewmodel.ShopViewModel,
    onBack: () -> Unit = {},
    onProductClick: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val localProducts by productViewModel.products.collectAsStateWithLifecycle()
    val favoriteIds by shopViewModel.favoriteProductIds.collectAsStateWithLifecycle()
    val colors = LocalAppColors.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    var selectedCategory by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("الكل") }
    var searchQuery by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var remoteProducts by remember { mutableStateOf<List<ProductEntity>>(emptyList()) }
    var nextCursor by remember { mutableStateOf<String?>(null) }
    var isFetching by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var retryTick by remember { mutableIntStateOf(0) }

    // Single shared category source (CategoryConstants); unknown local
    // categories are appended dynamically below.
    val baseCategories = com.example.ui.state.CategoryConstants.ALL

    val allCategories = remember(localProducts, baseCategories) {
        val known = baseCategories.map { it.name }.toSet()
        val extra = localProducts
            .map { it.category.trim() }
            .filter { it.isNotEmpty() && it !in known }
            .distinct()
            .mapIndexed { idx, name ->
                val palette = listOf(Color(0xFF0D9488), Color(0xFF2563EB), Color(0xFF9333EA), Color(0xFFCA8A04))
                com.example.ui.state.CatalogCategory(name, Icons.Default.LocalOffer, palette[idx % palette.size])
            }
        baseCategories + extra
    }

    LaunchedEffect(selectedCategory, searchQuery, retryTick) {
        delay(if (searchQuery.isBlank()) 50L else 280L)
        isFetching = true
        try {
            val (fetched, cursor) = productViewModel.fetchCatalogProducts(
                category = selectedCategory,
                search = searchQuery,
                cursor = null
            )
            remoteProducts = fetched
            nextCursor = cursor
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep whatever local matches exist; the empty state offers retry.
        } finally {
            isFetching = false
        }
    }

    // Merge/filter runs off the main thread (VM-owned pure function),
    // keyed on its inputs via produceState.
    val displayedProducts by produceState(
        initialValue = emptyList<ProductEntity>(),
        remoteProducts, localProducts, selectedCategory, searchQuery
    ) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            productViewModel.mergeCatalogProducts(remoteProducts, localProducts, selectedCategory, searchQuery)
        }
    }

    // Prefetch-on-scroll replaces the manual "load more" button (kept as a
    // fallback item below): fires when the grid nears its end.
    val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val nearGridEnd by androidx.compose.runtime.remember {
        derivedStateOf {
            val info = gridState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 4
        }
    }
    fun loadMoreCatalog() {
        val cursor = nextCursor ?: return
        if (isLoadingMore) return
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
                // Keep cursor/rows; scrolling again retries.
            } finally {
                isLoadingMore = false
            }
        }
    }
    LaunchedEffect(nearGridEnd, nextCursor) {
        if (nearGridEnd && nextCursor != null) loadMoreCatalog()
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
            if (displayedProducts.isEmpty() && isFetching) {
                // Skeleton grid while the first page is in flight (was: blank).
                com.example.ui.components.ShimmerEffectHost {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(6) { index ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(190.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .shimmerEffect()
                            )
                        }
                    }
                }
            } else if (displayedProducts.isEmpty() && !isFetching) {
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
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (searchQuery.isNotBlank()) {
                            OutlinedButton(
                                onClick = { searchQuery = "" },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) { Text("مسح البحث") }
                        }
                        Button(
                            onClick = { retryTick++ },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("إعادة المحاولة") }
                    }
                }
            } else {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(displayedProducts, key = { it.id }) { product ->
                        CatalogProductCard(
                            product = product,
                            isFavorite = product.id in favoriteIds,
                            onFavoriteToggle = { shopViewModel.toggleFavoriteProduct(product.id) },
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
                                    // Fallback only: scroll prefetch (above)
                                    // normally loads the next page first.
                                    onClick = { loadMoreCatalog() }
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
    isFavorite: Boolean = false,
    onFavoriteToggle: (() -> Unit)? = null,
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
                if (onFavoriteToggle != null) {
                    IconButton(
                        onClick = onFavoriteToggle,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(2.dp)
                            .size(48.dp)
                    ) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            contentDescription = "المفضّلة",
                            tint = if (isFavorite) Color(0xFFFF3B5C) else Color.White,
                            modifier = Modifier
                                .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                                .padding(8.dp)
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
                        text = remember(product.price, product.currency) {
                            formatPrice(product.price, product.currency)
                        },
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
