package com.example.ui.screens
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.data.database.ProductEntity
import com.example.ui.viewmodel.ProductViewModel
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import com.example.ui.theme.*
import com.example.ui.components.*
import com.example.ui.components.GsDivider
import androidx.paging.compose.collectAsLazyPagingItems
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
@OptIn(ExperimentalMaterial3Api::class, kotlinx.coroutines.FlowPreview::class)
@Composable
fun HomeScreen(
    productViewModel: ProductViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel(),
    authViewModel: com.example.ui.viewmodel.AuthViewModel,
    onNavigateToChat: () -> Unit,
    onProductClick: (String) -> Unit,
    onOpenDrawer: () -> Unit,
    onOrdersClick: () -> Unit = {},
    onOpenCategories: () -> Unit = {},
    ordersViewModel: com.example.ui.viewmodel.OrdersViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel(),
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    // No 300-row catalogue collect here anymore: the grid is paging-driven
    // and favorites mode resolves by id (favoriteProductsList).
    val favoriteProductIds by productViewModel.favoriteProductIds.collectAsStateWithLifecycle()
    val favoriteProducts by productViewModel.favoriteProductsList.collectAsStateWithLifecycle()
    val showOnlyFavorites by productViewModel.showOnlyFavorites.collectAsStateWithLifecycle()
    val isLoading by productViewModel.isLoading.collectAsStateWithLifecycle()
    val isRefreshing by productViewModel.isRefreshing.collectAsStateWithLifecycle()
    val orders by ordersViewModel.orders.collectAsStateWithLifecycle()
    val ordersCount = orders.size
    val isOffline by rememberIsOffline()
    // Search text is screen-local (saveable); the VM-owned searchQuery
    // StateFlow receives it debounced (300ms via snapshotFlow) and drives
    // BOTH feed sources, so a keystroke no longer restarts paging.
    var searchText by rememberSaveable { mutableStateOf("") }
    val searchQuery by productViewModel.searchQuery.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        snapshotFlow { searchText }
            .debounce(300)
            .distinctUntilChanged()
            .collect { productViewModel.setSearchQuery(it) }
    }
    var activeCategory by rememberSaveable { mutableStateOf("الكل") }
    val localProductsFlow = remember(activeCategory, searchQuery) {
        productViewModel.pagedLocalProducts(
            if (activeCategory == "الكل") "" else activeCategory,
            searchQuery.trim()
        )
    }
    val localOnlyPagedProducts = localProductsFlow.collectAsLazyPagingItems()
    // Server paging source (cursor via headers handled in ProductStore):
    // used whenever the debounced query is non-empty.
    val serverPagedProducts = productViewModel.pagedProducts.collectAsLazyPagingItems()
    val usePagedFeed = !showOnlyFavorites
    val useServerSearch = usePagedFeed && searchQuery.isNotBlank()
    val feedPagedProducts = if (useServerSearch) serverPagedProducts else localOnlyPagedProducts
    val serverPageRevision by productViewModel.serverPageRevision.collectAsStateWithLifecycle()
    // When a server page contains no products in the selected category, allow
    // a small auto-fill burst, then expose a manual continuation instead of
    // silently stopping or draining the entire remote catalogue.
    var emptyCategoryPageBurst by remember(activeCategory) { mutableIntStateOf(0) }
    var lastCategoryItemCount by remember(activeCategory) { mutableIntStateOf(0) }
    // Favorites mode only: category/search filter over the id-resolved
    // favorites list (no catalogue collect).
    val filteredFavorites by remember(favoriteProducts, activeCategory, searchQuery) {
        derivedStateOf {
            favoriteProducts.filter { product ->
                val matchesCategory = activeCategory == "الكل" || product.category == activeCategory
                val matchesSearch = searchQuery.isEmpty() ||
                        product.title.contains(searchQuery, ignoreCase = true) ||
                        product.description.contains(searchQuery, ignoreCase = true)
                matchesCategory && matchesSearch
            }
        }
    }
    val filteredProductPairs by remember(filteredFavorites) {
        derivedStateOf { filteredFavorites.chunked(2) }
    }
    // Infinite scroll: the next page of the feed is requested ONLY when the
    // user scrolls to the end of the list. The catalogue is never pulled in
    // one go.
    val homeListState = rememberSaveable(saver = androidx.compose.foundation.lazy.LazyListState.Saver) {
        androidx.compose.foundation.lazy.LazyListState()
    }
    val nearEndOfFeed by remember {
        derivedStateOf {
            val info = homeListState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(activeCategory) {
        lastCategoryItemCount = feedPagedProducts.itemCount
        emptyCategoryPageBurst = 0
    }
    LaunchedEffect(activeCategory, feedPagedProducts.itemCount) {
        if (feedPagedProducts.itemCount != lastCategoryItemCount) {
            lastCategoryItemCount = feedPagedProducts.itemCount
            // Matching products arrived (or the selected feed was reset).
            emptyCategoryPageBurst = 0
        }
    }
    LaunchedEffect(
        nearEndOfFeed,
        feedPagedProducts.itemCount,
        activeCategory,
        searchQuery,
        showOnlyFavorites,
        serverPageRevision
    ) {
        if (nearEndOfFeed && usePagedFeed && !useServerSearch) {
            if (emptyCategoryPageBurst < 3) {
                emptyCategoryPageBurst += 1
                productViewModel.loadMoreProducts()
            }
        }
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        HomeAppBar(
            onOpenDrawer = onOpenDrawer,
            onOrdersClick = onOrdersClick,
            onNavigateToChat = onNavigateToChat,
            ordersCount = ordersCount,
            lang = lang
        )
        OfflineBanner(
            isOffline = isOffline,
            onRetry = { productViewModel.refreshProducts() }
        )
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = { productViewModel.refreshProducts() },
            modifier = Modifier.fillMaxWidth().weight(1f)
        ) {
        LazyColumn(
            state = homeListState,
            modifier = Modifier.fillMaxWidth(),
            // Bottom inset comes from the NavHost/Scaffold padding only
            // (was a hardcoded 96dp double-counted under the bottom bar).
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            item {
                OutlinedTextField(
                    value = searchText,
                    onValueChange = { searchText = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    placeholder = { Text("ابحث عن منتج...", color = LocalAppColors.current.onSurfaceMuted) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                    trailingIcon = {
                        if (searchText.isNotBlank()) {
                            IconButton(onClick = { searchText = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "مسح", tint = LocalAppColors.current.onSurfaceMuted)
                            }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        imeAction = androidx.compose.ui.text.input.ImeAction.Search
                    ),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                        onSearch = {
                            val q = searchText.trim()
                            if (q.length >= 2) productViewModel.addSearchQuery(q)
                        }
                    ),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = LocalAppColors.current.border,
                        focusedContainerColor = LocalAppColors.current.surfaceVariant,
                        unfocusedContainerColor = LocalAppColors.current.surfaceVariant,
                        focusedTextColor = LocalAppColors.current.onSurface,
                        unfocusedTextColor = LocalAppColors.current.onSurface
                    )
                )
            }
            item {
                HeroBannerCarousel(onBannerClick = { category ->
                    activeCategory = category
                    searchText = ""
                    productViewModel.setShowOnlyFavorites(false)
                })
            }
            item {
                CategoryRow(
                    activeCategory = activeCategory,
                    onCategoryClick = { cat ->
                        if (cat == "المزيد") onOpenCategories()
                        else activeCategory = if (activeCategory == cat) "الكل" else cat
                    },
                    lang = lang
                )
            }
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = if (showOnlyFavorites) "المنتجات المفضلة" else if (activeCategory != "الكل") "منتجات: $activeCategory" else "أحدث العروض والمنتجات",
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 18.sp,
                            color = LocalAppColors.current.onBackground
                        )
                        if (usePagedFeed && feedPagedProducts.itemCount > 0) {
                            Text(
                                text = "تم تحميل ${feedPagedProducts.itemCount} منتج — مرّر للمزيد",
                                fontSize = 12.sp,
                                color = LocalAppColors.current.onSurfaceMuted
                            )
                        } else if (filteredFavorites.isNotEmpty()) {
                            Text(
                                text = "${filteredFavorites.size} منتج محلي مطابق",
                                fontSize = 12.sp,
                                color = LocalAppColors.current.onSurfaceMuted
                            )
                        }
                    }
                    if (activeCategory != "الكل" || showOnlyFavorites) {
                        Text(
                            text = "عرض الكل",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clickable {
                                    activeCategory = "الكل"
                                    searchText = ""
                                    productViewModel.setShowOnlyFavorites(false)
                                }
                                .padding(horizontal = 8.dp, vertical = 12.dp)
                        )
                    }
                }
            }

            if ((isLoading && filteredFavorites.isEmpty()) ||
                (usePagedFeed && feedPagedProducts.itemCount == 0 &&
                    feedPagedProducts.loadState.refresh is androidx.paging.LoadState.Loading)) {
                // ONE skeleton (was row + grid = ~55 shimmer transitions),
                // all boxes driven by a single shared transition clock.
                item {
                    ShimmerEffectHost {
                        ProductGridShimmer(count = 6)
                    }
                }
            } else if (usePagedFeed && feedPagedProducts.itemCount == 0 &&
                       feedPagedProducts.loadState.refresh is androidx.paging.LoadState.Error) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("تعذر تحميل المنتجات", color = LocalAppColors.current.onBackground)
                        TextButton(onClick = { feedPagedProducts.retry() }) { Text("إعادة المحاولة") }
                    }
                }
            } else if ((usePagedFeed && feedPagedProducts.itemCount == 0 && !isLoading) ||
                       (!usePagedFeed && filteredFavorites.isEmpty())) {
                item { EmptyProductsState(showOnlyFavorites = showOnlyFavorites) }
                if (
                    usePagedFeed &&
                    emptyCategoryPageBurst >= 3 &&
                    productViewModel.hasMoreServerProductPages()
                ) {
                    item {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            TextButton(
                                onClick = {
                                    emptyCategoryPageBurst = 0
                                    productViewModel.loadMoreProducts()
                                }
                            ) {
                                Text(if (activeCategory == "الكل") "تحميل المزيد من المنتجات" else "تحميل المزيد من هذا التصنيف")
                            }
                        }
                    }
                }
            } else {
                // Featured row peeks the paging snapshot (no catalogue collect).
                val featuredItems = if (usePagedFeed) feedPagedProducts.itemSnapshotList.items else emptyList()
                if (usePagedFeed && featuredItems.size > 2 && activeCategory == "الكل" && searchQuery.isBlank()) {
                    item {
                        Column(modifier = Modifier.padding(bottom = 8.dp)) {
                            Text(
                                text = "وصل حديثاً",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = LocalAppColors.current.onBackground,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(featuredItems.take(8), key = { "h_feat_" + it.id }) { product ->
                                    ProductItemCard(
                                        product = product,
                                        isFavorite = favoriteProductIds.contains(product.id),
                                        onFavoriteToggle = { productViewModel.toggleFavorite(product.id) },
                                        onClick = { onProductClick(product.id) }
                                    )
                                }
                            }
                        }
                    }
                    item {
                        Text(
                            text = "جميع المنتجات",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = LocalAppColors.current.onBackground,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp)
                        )
                    }
                }

                if (usePagedFeed) {
                    items(
                        (feedPagedProducts.itemCount + 1) / 2,
                        // Stable key by row index. Keying on the peeked product id
                        // changed as soon as a paging placeholder resolved, which
                        // disposed and recreated every row (lost scroll state and
                        // animations).
                        key = { rowIndex -> "paged_product_row_$rowIndex" }
                    ) { rowIndex ->
                        val firstIndex = rowIndex * 2
                        val first = feedPagedProducts[firstIndex]
                        val secondIndex = firstIndex + 1
                        val second = if (secondIndex < feedPagedProducts.itemCount) feedPagedProducts[secondIndex] else null
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (first != null) {
                                ProductItemCard(
                                    product = first,
                                    isFavorite = favoriteProductIds.contains(first.id),
                                    onFavoriteToggle = { productViewModel.toggleFavorite(first.id) },
                                    onClick = { onProductClick(first.id) },
                                    modifier = Modifier.weight(1f)
                                )
                            } else {
                                Spacer(modifier = Modifier.weight(1f).height(180.dp))
                            }
                            if (second != null) {
                                ProductItemCard(
                                    product = second,
                                    isFavorite = favoriteProductIds.contains(second.id),
                                    onFavoriteToggle = { productViewModel.toggleFavorite(second.id) },
                                    onClick = { onProductClick(second.id) },
                                    modifier = Modifier.weight(1f)
                                )
                            } else {
                                Spacer(modifier = Modifier.weight(1f).height(180.dp))
                            }
                        }
                    }
                    if (feedPagedProducts.loadState.append is androidx.paging.LoadState.Loading) {
                        item {
                            // Skeleton append row instead of a spinner jump.
                            ShimmerEffectHost {
                                ProductGridShimmer(count = 2)
                            }
                        }
                    }
                    if (feedPagedProducts.loadState.append is androidx.paging.LoadState.Error) {
                        item {
                            TextButton(
                                onClick = { feedPagedProducts.retry() },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("تعذر تحميل المزيد — إعادة المحاولة") }
                        }
                    }
                    if (
                        emptyCategoryPageBurst >= 3 &&
                        productViewModel.hasMoreServerProductPages()
                    ) {
                        item {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                TextButton(
                                    onClick = {
                                        emptyCategoryPageBurst = 0
                                        productViewModel.loadMoreProducts()
                                    }
                                ) {
                                    Text(if (activeCategory == "الكل") "تحميل المزيد من المنتجات" else "تحميل المزيد من هذا التصنيف")
                                }
                            }
                        }
                    }
                } else {
                    items(filteredProductPairs, key = { pair -> "grid_row_" + pair.first().id }) { pair ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            ProductItemCard(
                                product = pair[0],
                                isFavorite = favoriteProductIds.contains(pair[0].id),
                                onFavoriteToggle = { productViewModel.toggleFavorite(pair[0].id) },
                                onClick = { onProductClick(pair[0].id) },
                                modifier = Modifier.weight(1f)
                            )
                            if (pair.size > 1) {
                                ProductItemCard(
                                    product = pair[1],
                                    isFavorite = favoriteProductIds.contains(pair[1].id),
                                    onFavoriteToggle = { productViewModel.toggleFavorite(pair[1].id) },
                                    onClick = { onProductClick(pair[1].id) },
                                    modifier = Modifier.weight(1f)
                                )
                            } else {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
        }
    }
}
data class BannerData(
    val title: String,
    val subtitle: String,
    val cta: String,
    val gradient: List<Color>,
    val drawableRes: Int,
    val category: String = "الكل"
)
@Composable
fun HeroBannerCarousel(onBannerClick: (String) -> Unit = {}) {
    // Keyed on the colour scheme so switching light/dark refreshes the banner
    // gradients instead of keeping stale colours from the first composition.
    // The scheme is read here, in composable context: reading
    // MaterialTheme.colorScheme inside remember{} is illegal.
    val scheme = MaterialTheme.colorScheme
    val banners = remember(scheme) {
        listOf(
            BannerData(
                title = "تسوق كل ما تحتاجه\nمن المغرب",
                subtitle = "ادعم تجارنا المحليين",
                cta = "اكتشف الآن",
                gradient = listOf(scheme.primary, scheme.primaryContainer),
                drawableRes = com.example.R.drawable.banner_shop,
                category = "الكل"
            ),
            BannerData(
                title = "أحدث الإلكترونيات\nبأسعار مميزة",
                subtitle = "اكتشف الأجهزة والإلكترونيات",
                cta = "تسوق الآن",
                gradient = listOf(scheme.secondary, scheme.secondaryContainer),
                drawableRes = com.example.R.drawable.banner_electronics,
                category = "إلكترونيات"
            ),
            BannerData(
                title = "أزياء عصرية\nلكل المناسبات",
                subtitle = "تشكيلة واسعة من الملابس",
                cta = "تصفح المجموعة",
                gradient = listOf(scheme.tertiary, scheme.tertiaryContainer),
                drawableRes = com.example.R.drawable.banner_fashion,
                category = "ملابس"
            ),
            BannerData(
                title = "لمنزلك الأحلام\nكل ما تحتاجه",
                subtitle = "أثاث وديكور واحتياجات يومية",
                cta = "اكتشف المنتجات",
                gradient = listOf(scheme.primary, scheme.primaryContainer),
                drawableRes = com.example.R.drawable.banner_home_deals,
                category = "منازل"
            )
        )
    }
    val pagerState = rememberPagerState(pageCount = { banners.size })
    // No auto-advance: a static, swipeable hero avoids a 4-second recomposition
    // loop on a weak device and respects the user's reading pace.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(180.dp)
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(24.dp)),
            beyondViewportPageCount = 1
        ) { pageIndex ->
            val banner = banners[pageIndex]
            BannerCard(banner = banner, onClick = { onBannerClick(banner.category) })
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            repeat(banners.size) { index ->
                val isActive = pagerState.currentPage == index
                Box(
                    modifier = Modifier
                        .size(if (isActive) 8.dp else 6.dp)
                        .clip(CircleShape)
                        .background(
                            if (isActive) Color.White else Color.White.copy(alpha = 0.4f)
                        )
                )
            }
        }
    }
}
@Composable
private fun BannerCard(banner: BannerData, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Whole banner is the CTA (was: only the small inner chip).
            .clickable { onClick() }
            .background(
                Brush.linearGradient(colors = banner.gradient)
            )
    ) {
        androidx.compose.foundation.Image(
            painter = androidx.compose.ui.res.painterResource(banner.drawableRes),
            contentDescription = banner.title,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
        // Brush gradients are physical: mirror the dark side in RTL so it
        // stays behind the (start-aligned) text column.
        val isRtlBanner = androidx.compose.ui.platform.LocalLayoutDirection.current ==
            androidx.compose.ui.unit.LayoutDirection.Rtl
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        colors = if (isRtlBanner) listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.1f),
                            Color.Black.copy(alpha = 0.5f)
                        ) else listOf(
                            Color.Black.copy(alpha = 0.5f),
                            Color.Black.copy(alpha = 0.1f),
                            Color.Transparent
                        )
                    )
                )
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
            modifier = Modifier
                .weight(1.2f),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = banner.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                lineHeight = 24.sp
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = banner.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.8f)
            )
            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                onClick = onClick,
                shape = RoundedCornerShape(AppRadius.sm),
                color = Color.White.copy(alpha = 0.18f),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxHeight()) {
                    Text(
                        text = banner.cta,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .weight(0.6f)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .background(Color.White.copy(alpha = 0.12f), CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.LocalMall,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.size(30.dp)
                )
            }
        }
        }
    }
}
@Composable
fun HomeAppBar(
    onOpenDrawer: () -> Unit,
    onOrdersClick: () -> Unit,
    onNavigateToChat: () -> Unit,
    ordersCount: Int,
    lang: AppLanguage
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            com.example.ui.components.AppLogoMini(size = 40.dp, corner = 12.dp)
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = "Ghassanstore",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Black,
                    color = LocalAppColors.current.onBackground,
                    maxLines = 1
                )
                Text(
                    text = if (lang == AppLanguage.ENGLISH) "Moroccan Marketplace" else "سوق المغرب الأصيل",
                    style = MaterialTheme.typography.labelSmall,
                    color = LocalAppColors.current.onSurfaceMuted,
                    maxLines = 1
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(contentAlignment = Alignment.TopEnd) {
                IconButton(
                    onClick = onOrdersClick,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        Icons.Default.ShoppingCart,
                        contentDescription = "طلباتي",
                        tint = LocalAppColors.current.onBackground,
                        modifier = Modifier.size(24.dp)
                    )
                }
                if (ordersCount > 0) {
                    Box(
                        modifier = Modifier
                            .offset(x = 4.dp, y = (-4).dp)
                            .size(18.dp)
                            .background(MaterialTheme.colorScheme.error, CircleShape)
                            .border(1.5.dp, Color.White, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (ordersCount > 9) "9+" else "$ordersCount",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            IconButton(
                onClick = onNavigateToChat,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    Icons.Default.ChatBubbleOutline,
                    contentDescription = "الرسائل",
                    tint = LocalAppColors.current.onBackground,
                    modifier = Modifier.size(22.dp)
                )
            }
            IconButton(
                onClick = onOpenDrawer,
                modifier = Modifier
                    .size(48.dp)
                    .background(LocalAppColors.current.surfaceVariant.copy(alpha = 0.9f), CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.06f), CircleShape)
            ) {
                Icon(Icons.Default.Menu, contentDescription = "القائمة", tint = LocalAppColors.current.onBackground, modifier = Modifier.size(22.dp))
            }
        }
    }
}
@Composable
fun CategoryRow(
    activeCategory: String,
    onCategoryClick: (String) -> Unit,
    lang: AppLanguage
) {
    val surfaceVariant = LocalAppColors.current.surfaceVariant
    val primary = MaterialTheme.colorScheme.primary
    // Featured subset resolved from the shared CategoryConstants by name
    // (single category source). "ملابس"/"المزيد" have no constant entry:
    // ملابس is a legacy umbrella name (products store ملابس رجالية/نسائية…)
    // and المزيد is a navigation action, so both stay local definitions.
    val categories = remember(surfaceVariant, primary) {
        fun featured(name: String, fallbackIcon: androidx.compose.ui.graphics.vector.ImageVector) =
            com.example.ui.state.CategoryConstants.byName(name)?.let { c ->
                CategoryData(c.name, c.icon, primary, surfaceVariant)
            } ?: CategoryData(name, fallbackIcon, primary, surfaceVariant)
        listOf(
            featured("سيارات", Icons.Default.DirectionsCar),
            featured("إلكترونيات", Icons.Default.PhoneAndroid),
            CategoryData("ملابس", Icons.Default.Checkroom, primary, surfaceVariant),
            featured("منازل", Icons.Default.Home),
            CategoryData("المزيد", Icons.Default.GridView, primary, surfaceVariant)
        )
    }
    Column {
        Text(
            text = "الفئات الشهيرة",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = LocalAppColors.current.onSurface,
            modifier = Modifier.padding(horizontal = AppSpacing.lg, vertical = 4.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp, horizontal = AppSpacing.lg),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            categories.forEach { category ->
                val isSelected = activeCategory == category.name
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .selectable(
                            selected = isSelected,
                            onClick = { onCategoryClick(category.name) },
                            role = androidx.compose.ui.semantics.Role.RadioButton
                        )
                ) {
                    Surface(
                        shape = RoundedCornerShape(AppRadius.md),
                        color = if (isSelected) MaterialTheme.colorScheme.primary else LocalAppColors.current.surfaceVariant,
                        modifier = Modifier.size(52.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = category.icon,
                                contentDescription = category.name,
                                tint = if (isSelected) Color.White else LocalAppColors.current.onSurfaceMuted,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Text(
                        text = category.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else LocalAppColors.current.onSurfaceMuted,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }
    }
}
data class CategoryData(
    val name: String,
    val icon: ImageVector,
    val iconColor: Color,
    val bgColor: Color
)
// ProductSkeletonList/ProductItemSkeleton deleted: grep-zero callers (ProductGridShimmer is the live skeleton).
@Composable
fun EmptyProductsState(showOnlyFavorites: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        if (showOnlyFavorites) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.FavoriteBorder, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(36.dp))
                Text(text = "مفضلتك فارغة حالياً", color = LocalAppColors.current.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "تصفح ريلز المنتجات وقم بالإعجاب بها لتظهر هنا كوصول سريع لمنتجاتك المفضلة!",
                    color = LocalAppColors.current.onSurfaceMuted,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(vertical = 24.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .background(
                            Brush.radialGradient(colors = listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f), Color.Transparent)),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Search, contentDescription = "فارغ", tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f), modifier = Modifier.size(40.dp))
                }
                Text(text = "لا توجد منتجات مطابقة", color = LocalAppColors.current.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(text = "جرب البحث بكلمات مختلفة أو تصفح فئات أخرى.", color = LocalAppColors.current.onSurfaceMuted, fontSize = 12.sp, textAlign = TextAlign.Center)
            }
        }
    }
}
@Composable
fun ProductItemCard(
    product: ProductEntity,
    isFavorite: Boolean,
    onFavoriteToggle: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.width(168.dp)
) {
    val (displayImage, isBarcode) = remember(product.logoUri, product.imagesUris, product.barcodeImageUri) {
        val raw = when {
            product.logoUri.isNotBlank() && product.logoUri != "placeholder" && product.logoUri != "default_logo" -> product.logoUri
            product.imagesUris.isNotBlank() -> product.imagesUris.split(",").firstOrNull()?.takeIf { it.isNotBlank() } ?: ""
            product.barcodeImageUri.isNotBlank() -> product.barcodeImageUri
            else -> ""
        }
        val url = if (raw.isBlank()) "" else com.example.core.util.MediaUtils.resolveMediaUrl(raw)
        val barcode = raw.isNotBlank() && raw == product.barcodeImageUri && product.logoUri.isBlank()
        Pair(url, barcode)
    }
    GsCard(
        modifier = modifier
            .clickable { onClick() },
        containerColor = LocalAppColors.current.surfaceVariant
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(138.dp)
                    .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                    .background(if (isBarcode) Color.White else Color.DarkGray.copy(alpha = 0.15f))
            ) {
                if (displayImage.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Brush.linearGradient(colors = listOf(LocalAppColors.current.surfaceVariant, LocalAppColors.current.surfaceHigh))),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.ShoppingCart, contentDescription = product.title, modifier = Modifier.size(40.dp), tint = LocalAppColors.current.onSurfaceMuted)
                    }
                } else {
                    AsyncImage(
                        model = rememberThumbRequest(displayImage, 480),
                        contentDescription = product.title,
                        modifier = Modifier.fillMaxSize().padding(if (isBarcode) AppSpacing.sm else 0.dp),
                        contentScale = if (isBarcode) ContentScale.Fit else ContentScale.Crop,
                        placeholder = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                        error = painterResource(id = com.example.R.drawable.ic_image_placeholder)
                    )
                    if (!isBarcode) {
                        Box(
                            modifier = Modifier.fillMaxSize()
                                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.35f))))
                        )
                    }
                    if (isBarcode) {
                        Box(
                            modifier = Modifier.align(Alignment.TopStart).padding(AppSpacing.xs)
                                .background(LocalAppColors.current.success, RoundedCornerShape(AppRadius.xs)).padding(horizontal = AppSpacing.xs, vertical = 2.dp)
                        ) {
                            Text("باركود", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (!isBarcode) {
                    Box(
                        modifier = Modifier
                            .padding(AppSpacing.sm)
                            .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(AppRadius.sm))
                            .border(0.5.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(AppRadius.sm))
                            .padding(horizontal = AppSpacing.sm, vertical = 4.dp)
                            .align(Alignment.TopStart)
                    ) {
                        Text(text = product.category, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
                IconButton(
                    onClick = onFavoriteToggle,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = 6.dp)
                        .size(40.dp)
                        .background(
                            if (isFavorite) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f),
                            CircleShape
                        )
                        .border(0.5.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                ) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = "المفضّلة",
                        tint = Color.White,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Text(
                    text = product.title,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = LocalAppColors.current.onBackground
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(vertical = 4.dp)
                ) {
                    Text(
                        text = remember(product.price, product.currency) {
                            formatPrice(product.price, product.currency)
                        },
                        color = LocalAppColors.current.warning,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 15.sp
                    )
                    if (product.rating > 0) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            Icon(Icons.Default.Star, null, tint = LocalAppColors.current.warning, modifier = Modifier.size(12.dp))
                            Text("${product.rating}", fontSize = 11.sp, color = LocalAppColors.current.onSurfaceMuted, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(Icons.Default.LocationOn, null, tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(11.dp))
                        Text(text = product.address.trim().ifBlank { product.commercialZone.trim() }.ifBlank { "المغرب" }, fontSize = 11.sp, color = LocalAppColors.current.onSurfaceMuted, maxLines = 1)
                    }
                    if (product.quantity <= 5) {
                        Text(
                            text = if (product.quantity <= 0) "نفد" else "باقي ${product.quantity}",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (product.quantity <= 0) MaterialTheme.colorScheme.error else LocalAppColors.current.warning,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }
    }
}
