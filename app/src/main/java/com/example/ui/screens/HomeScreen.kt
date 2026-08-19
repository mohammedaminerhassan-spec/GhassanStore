package com.example.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import coil.compose.AsyncImage
import com.example.data.database.ProductEntity
import com.example.ui.viewmodel.ProductViewModel
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import com.example.ui.theme.*
import com.example.ui.components.*
import com.example.ui.components.GsDivider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    productViewModel: ProductViewModel,
    authViewModel: com.example.ui.viewmodel.AuthViewModel,
    onNavigateToChat: () -> Unit,
    onNavigateToTab: (Int) -> Unit,
    onProductClick: (String) -> Unit,
    onOpenDrawer: () -> Unit,
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsState()
    val products by productViewModel.products.collectAsState()
    val favoriteProductIds by productViewModel.favoriteProductIds.collectAsState()
    val searchHistory by productViewModel.searchHistory.collectAsState()
    val showOnlyFavorites by productViewModel.showOnlyFavorites.collectAsState()
    val isLoading by productViewModel.isLoading.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var activeCategory by remember { mutableStateOf("الكل") }
    var isSearchFocused by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()

    val categorySuggestions = listOf("إلكترونيات", "ملابس", "سيارات", "منازل", "ساعات")
    val filteredSuggestions by remember(searchQuery, categorySuggestions) {
        derivedStateOf {
            if (searchQuery.isBlank()) categorySuggestions
            else categorySuggestions.filter { it.contains(searchQuery, ignoreCase = true) }
        }
    }

    val filteredProducts by remember(products, activeCategory, searchQuery, showOnlyFavorites, favoriteProductIds) {
        derivedStateOf {
            products.filter { product ->
                val matchesCategory = activeCategory == "الكل" || product.category == activeCategory
                val matchesSearch = searchQuery.isEmpty() ||
                        product.title.contains(searchQuery, ignoreCase = true) ||
                        product.description.contains(searchQuery, ignoreCase = true)
                val matchesFavorite = !showOnlyFavorites || favoriteProductIds.contains(product.id)
                matchesCategory && matchesSearch && matchesFavorite
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        HomeAppBar(
            searchQuery = searchQuery,
            onSearchChange = { searchQuery = it },
            onSearchFocusChange = { isSearchFocused = it },
            onClearSearch = { searchQuery = ""; isSearchFocused = false },
            onOpenDrawer = onOpenDrawer,
            lang = lang
        )

        if (isSearchFocused) {
            SearchSuggestionsDropdown(
                filteredSuggestions = filteredSuggestions,
                searchHistory = searchHistory,
                onSuggestionClick = { suggestion ->
                    searchQuery = suggestion
                    isSearchFocused = false
                    productViewModel.addSearchQuery(suggestion)
                },
                onHistoryClick = { query ->
                    searchQuery = query
                    isSearchFocused = false
                },
                onHistoryRemove = { query ->
                    productViewModel.removeSearchQuery(query)
                },
                onClearHistory = { productViewModel.clearSearchHistory() },
                lang = lang
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(scrollState)
                .padding(bottom = 80.dp)
        ) {
            HeroBannerCarousel()

            CategoryRow(
                activeCategory = activeCategory,
                onCategoryClick = { cat -> activeCategory = if (activeCategory == cat) "الكل" else cat },
                lang = lang
            )

            ProductsSection(
                products = filteredProducts,
                isLoading = isLoading,
                showOnlyFavorites = showOnlyFavorites,
                favoriteProductIds = favoriteProductIds,
                onProductClick = onProductClick,
                onFavoriteToggle = { productViewModel.toggleFavorite(it) },
                onShowAllClick = {
                    activeCategory = "الكل"
                    searchQuery = ""
                    productViewModel.setShowOnlyFavorites(false)
                },
                lang = lang
            )
        }
    }
}

// ═══════════════════════════════════════════════════════════════
// AUTO-ROTATING HERO BANNER CAROUSEL
// ═══════════════════════════════════════════════════════════════

data class BannerData(
    val title: String,
    val subtitle: String,
    val cta: String,
    val gradient: List<Color>,
    val drawableRes: Int
)

@Composable
fun HeroBannerCarousel() {
    val context = LocalContext.current
    val banners = remember {
        listOf(
            BannerData(
                title = "تسوق كل ما تحتاجه\nمن المغرب",
                subtitle = "ادعم تجارنا المحليين",
                cta = "اكتشف الآن",
                gradient = listOf(Color(0xFF7C3AED), Color(0xFF4C1D95), Color(0xFF2D1B69)),
                drawableRes = com.example.R.drawable.banner_shop
            ),
            BannerData(
                title = "أحدث الإلكترونيات\nبأسعار مميزة",
                subtitle = "عروض حصرية للمغرب",
                cta = "تسوق الآن",
                gradient = listOf(Color(0xFF3B82F6), Color(0xFF1E40AF), Color(0xFF0F172A)),
                drawableRes = com.example.R.drawable.banner_electronics
            ),
            BannerData(
                title = "أزياء عصرية\nلكل المناسبات",
                subtitle = "تشكيلة واسعة من الملابس",
                cta = "تصفح المجموعة",
                gradient = listOf(Color(0xFF10B981), Color(0xFF065F46), Color(0xFF064E3B)),
                drawableRes = com.example.R.drawable.banner_fashion
            ),
            BannerData(
                title = "لمنزلك الأحلام\nكل ما تحتاجه",
                subtitle = "عروض المنازل والمفروشات",
                cta = "اكتشف العروض",
                gradient = listOf(Color(0xFFF59E0B), Color(0xFF92400E), Color(0xFF78350F)),
                drawableRes = com.example.R.drawable.banner_home_deals
            )
        )
    }

    val pagerState = rememberPagerState(pageCount = { banners.size })
    val scope = rememberCoroutineScope()

    // Auto-scroll every 4 seconds
    LaunchedEffect(Unit) {
        while (true) {
            delay(4000)
            val nextPage = (pagerState.currentPage + 1) % banners.size
            scope.launch {
                pagerState.animateScrollToPage(nextPage)
            }
        }
    }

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
            BannerCard(banner = banner, context = context)
        }

        // Pagination dots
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
private fun BannerCard(banner: BannerData, context: Context) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(colors = banner.gradient)
            )
    ) {
        AsyncImage(
            model = banner.drawableRes,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )

        // Dark overlay for text readability
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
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
                modifier = Modifier.weight(1.2f),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = banner.title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    lineHeight = 24.sp
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = banner.subtitle,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White.copy(alpha = 0.8f)
                )
                Spacer(modifier = Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .background(
                            Color.White.copy(alpha = 0.15f),
                            RoundedCornerShape(12.dp)
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = banner.cta,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }

            // Location pin / decoration
            Box(
                modifier = Modifier
                    .weight(0.6f)
                    .fillMaxHeight(),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(Color.White.copy(alpha = 0.15f), CircleShape)
                        .border(3.dp, Color.White.copy(alpha = 0.25f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.LocationOn,
                        contentDescription = "Morocco",
                        tint = Color(0xFF10B981),
                        modifier = Modifier.size(36.dp)
                    )
                }
            }
        }
    }
}

// ═══════════════════════════════════════════════════════════════
// APP BAR
// ═══════════════════════════════════════════════════════════════

@Composable
fun HomeAppBar(
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onSearchFocusChange: (Boolean) -> Unit,
    onClearSearch: () -> Unit,
    onOpenDrawer: () -> Unit,
    lang: AppLanguage
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onOpenDrawer,
            modifier = Modifier
                .size(40.dp)
                .background(LocalAppColors.current.surfaceVariant, CircleShape)
        ) {
            Icon(Icons.Default.Menu, contentDescription = "Drawer", tint = LocalAppColors.current.onBackground, modifier = Modifier.size(24.dp))
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {

            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(Brush.linearGradient(GradientBrand), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.LocalMall, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
        }

        Spacer(Modifier.weight(1f))

        GsTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            modifier = Modifier.width(280.dp),
            placeholder = "ابحث عن منتج...",
            leadingIcon = Icons.Default.Search,
            trailingIcon = if (searchQuery.isNotEmpty()) Icons.Default.Close else null,
            trailingIconOnClick = onClearSearch,
            singleLine = true
        )
    }
}

// ═══════════════════════════════════════════════════════════════
// SEARCH SUGGESTIONS DROPDOWN
// ═══════════════════════════════════════════════════════════════

@Composable
fun SearchSuggestionsDropdown(
    filteredSuggestions: List<String>,
    searchHistory: List<String>,
    onSuggestionClick: (String) -> Unit,
    onHistoryClick: (String) -> Unit,
    onHistoryRemove: (String) -> Unit,
    onClearHistory: () -> Unit,
    lang: AppLanguage
) {
    AnimatedVisibility(
        visible = filteredSuggestions.isNotEmpty() || searchHistory.isNotEmpty(),
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically()
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surface),
            shape = RoundedCornerShape(AppRadius.lg),
            border = BorderStroke(1.dp, LocalAppColors.current.border)
        ) {
            Column {
                if (filteredSuggestions.isNotEmpty()) {
                    Row(
                        modifier = Modifier.padding(horizontal = AppSpacing.md, vertical = AppSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs)
                    ) {
                        Icon(Icons.Default.TrendingUp, contentDescription = null, tint = Brand, modifier = Modifier.size(14.dp))
                        Text(text = "اقتراحات", style = MaterialTheme.typography.labelSmall, color = LocalAppColors.current.onSurfaceMuted, fontWeight = FontWeight.Bold)
                    }
                    filteredSuggestions.take(4).forEach { suggestion ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSuggestionClick(suggestion) }
                                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.sm),
                            horizontalArrangement = Arrangement.spacedBy(AppSpacing.md),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Search, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(16.dp))
                            Text(text = suggestion, style = MaterialTheme.typography.bodySmall, color = LocalAppColors.current.onSurface)
                        }
                    }
                }

                if (searchHistory.isNotEmpty()) {
                    GsDivider(modifier = Modifier.padding(horizontal = AppSpacing.md))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AppSpacing.md, vertical = AppSpacing.sm),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs)
                        ) {
                            Icon(Icons.Default.History, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(14.dp))
                            Text(text = "سجل البحث", style = MaterialTheme.typography.labelSmall, color = LocalAppColors.current.onSurfaceMuted, fontWeight = FontWeight.Bold)
                        }
                        Text(text = "مسح", style = MaterialTheme.typography.labelSmall, color = Error, modifier = Modifier.clickable { onClearHistory() })
                    }
                    searchHistory.take(5).forEach { histItem ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onHistoryClick(histItem) }
                                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.sm),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(AppSpacing.md),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.History, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(16.dp))
                                Text(text = histItem, style = MaterialTheme.typography.bodySmall, color = LocalAppColors.current.onSurface)
                            }
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Remove",
                                tint = LocalAppColors.current.onSurfaceMuted,
                                modifier = Modifier.size(16.dp).clickable { onHistoryRemove(histItem) }
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(AppSpacing.sm))
            }
        }
    }
}

// ═══════════════════════════════════════════════════════════════
// CATEGORIES (with auto-highlight)
// ═══════════════════════════════════════════════════════════════

@Composable
fun CategoryRow(
    activeCategory: String,
    onCategoryClick: (String) -> Unit,
    lang: AppLanguage
) {
    val categories = remember {
        listOf(
            CategoryData("سيارات", Icons.Default.DirectionsCar, Color(0xFF8B5CF6), Color(0xFFEDE9FE)),
            CategoryData("إلكترونيات", Icons.Default.PhoneAndroid, Color(0xFF3B82F6), Color(0xFFDBEAFE)),
            CategoryData("ملابس", Icons.Default.Checkroom, Color(0xFF10B981), Color(0xFFD1FAE5)),
            CategoryData("منازل", Icons.Default.Home, Color(0xFFF59E0B), Color(0xFFFEF3C7)),
            CategoryData("هدايا", Icons.Default.CardGiftcard, Color(0xFFF43F5E), Color(0xFFFFE4E6)),
            CategoryData("طعام", Icons.Default.LocalDining, Color(0xFF14B8A6), Color(0xFFCCFBF1)),
            CategoryData("المزيد", Icons.Default.GridView, Color(0xFFEC4899), Color(0xFFFCE7F3))
        )
    }

    Column {
        Text(
            text = "الفئات الشهيرة",
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp, horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            categories.forEach { category ->
                val isSelected = activeCategory == category.name
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onCategoryClick(category.name) }
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .then(
                                if (isSelected) Modifier
                                    .background(category.iconColor, RoundedCornerShape(16.dp))
                                    .border(2.dp, Color.White, RoundedCornerShape(16.dp))
                                else Modifier
                                    .background(category.bgColor, RoundedCornerShape(16.dp))
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = category.icon,
                            contentDescription = category.name,
                            tint = if (isSelected) Color.White else category.iconColor,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Text(
                        text = category.name,
                        fontSize = 12.sp,
                        color = if (isSelected) Brand else LocalAppColors.current.onSurfaceMuted,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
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

// ═══════════════════════════════════════════════════════════════
// PRODUCTS SECTION
// ═══════════════════════════════════════════════════════════════

@Composable
fun ProductsSection(
    products: List<ProductEntity>,
    isLoading: Boolean,
    showOnlyFavorites: Boolean,
    favoriteProductIds: Set<String>,
    onProductClick: (String) -> Unit,
    onFavoriteToggle: (String) -> Unit,
    onShowAllClick: () -> Unit,
    lang: AppLanguage
) {
    var skeletonTimeout by remember { mutableStateOf(false) }

    LaunchedEffect(isLoading, products.size) {
        if (isLoading && products.isEmpty()) {
            delay(3000)
            skeletonTimeout = true
        }
    }

    Row(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = if (showOnlyFavorites) "المنتجات المفضلة" else "أحدث المنتجات",
            fontWeight = FontWeight.ExtraBold,
            fontSize = 17.sp,
            color = Color.White
        )
        Text(
            text = "عرض الكل",
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = Brand,
            modifier = Modifier.clickable { onShowAllClick() }
        )
    }

    if ((isLoading || products.isEmpty()) && !showOnlyFavorites && !skeletonTimeout) {
        ProductSkeletonList()
    } else if (products.isEmpty() && showOnlyFavorites) {
        EmptyProductsState(showOnlyFavorites = true)
    } else if (products.isEmpty() && skeletonTimeout) {
        EmptyProductsState(showOnlyFavorites = false)
    } else {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
        ) {
            items(products, key = { it.id }) { product ->
                ProductItemCard(
                    product = product,
                    isFavorite = favoriteProductIds.contains(product.id),
                    onFavoriteToggle = { onFavoriteToggle(product.id) },
                    onClick = { onProductClick(product.id) }
                )
            }
        }
    }
}

@Composable
fun ProductSkeletonList() {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        items(5, key = { it }) {
            ProductItemSkeleton()
        }
    }
}

@Composable
fun ProductItemSkeleton() {
    GsCard(modifier = Modifier.width(160.dp), containerColor = LocalAppColors.current.surfaceVariant) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(115.dp)
                    .shimmerEffect()
            )
            Column(modifier = Modifier.padding(10.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.7f)
                        .height(14.dp)
                        .shimmerEffect()
                        .clip(RoundedCornerShape(4.dp))
                )
                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.5f)
                        .height(16.dp)
                        .shimmerEffect()
                        .clip(RoundedCornerShape(4.dp))
                )
                Spacer(modifier = Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.3f)
                        .height(10.dp)
                        .shimmerEffect()
                        .clip(RoundedCornerShape(4.dp))
                )
                Spacer(modifier = Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .align(Alignment.End)
                        .size(32.dp)
                        .shimmerEffect()
                        .clip(CircleShape)
                )
            }
        }
    }
}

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
                Icon(Icons.Default.FavoriteBorder, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(36.dp))
                Text(text = "مفضلتك فارغة حالياً", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "تصفح ريلز المنتجات وقم بالإعجاب بها لتظهر هنا كوصول سريع لمنتجاتك المفضلة!",
                    color = Color.Gray,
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
                            Brush.radialGradient(colors = listOf(Brand.copy(alpha = 0.2f), Color.Transparent)),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Search, contentDescription = "Empty", tint = Brand.copy(alpha = 0.8f), modifier = Modifier.size(40.dp))
                }
                Text(text = "لا توجد منتجات مطابقة", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(text = "جرب البحث بكلمات مختلفة أو تصفح فئات أخرى.", color = Color.LightGray, fontSize = 12.sp, textAlign = TextAlign.Center)
            }
        }
    }
}

// ═══════════════════════════════════════════════════════════════
// PRODUCT ITEM CARD
// ═══════════════════════════════════════════════════════════════

@Composable
fun ProductItemCard(
    product: ProductEntity,
    isFavorite: Boolean,
    onFavoriteToggle: () -> Unit,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    GsCard(
        modifier = Modifier
            .width(165.dp)
            .clickable { onClick() },
        containerColor = LocalAppColors.current.surfaceVariant
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(130.dp)
                    .background(Color.DarkGray.copy(alpha = 0.15f))
            ) {
                if (product.logoUri.isEmpty() || product.logoUri == "placeholder" || product.logoUri == "default_logo") {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Brush.linearGradient(colors = listOf(Color(0xFF1E293B), Color(0xFF334155)))),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.ShoppingCart, contentDescription = null, modifier = Modifier.size(40.dp), tint = Color.LightGray)
                    }
                } else {
                    AsyncImage(
                        model = product.logoUri,
                        contentDescription = product.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }

                Box(
                    modifier = Modifier
                        .padding(8.dp)
                        .background(Color(0xFF8B5CF6).copy(alpha = 0.9f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .align(Alignment.TopStart)
                ) {
                    Text(text = product.category, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }

                IconButton(
                    onClick = onFavoriteToggle,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 4.dp, end = 4.dp)
                        .size(28.dp)
                        .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                ) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = "Favorite",
                        tint = if (isFavorite) Color.Red else Color.White,
                        modifier = Modifier.size(14.dp)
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
                Text(
                    text = "${product.price} ${product.currency}",
                    color = Color(0xFFFBBF24), // Premium Gold
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(vertical = 4.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "المغرب", fontSize = 11.sp, color = LocalAppColors.current.onSurfaceMuted, maxLines = 1)
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .background(Brush.linearGradient(GradientBrand), CircleShape)
                            .clickable { launchWhatsAppIntent(context, product) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Chat, contentDescription = "WhatsApp", tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

fun launchWhatsAppIntent(context: Context, product: ProductEntity) {
    val phone = product.merchantPhone.takeIf { it.isNotBlank() } ?: product.whatsappNumber
    if (phone.isBlank()) return
    val msg = "مرحباً، أود الاستفسار عن: ${product.title}"
    try {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            data = Uri.parse(
                "https://api.whatsapp.com/send?phone=$phone&text=${java.net.URLEncoder.encode(msg, "UTF-8")}"
            )
        }
        context.startActivity(intent)
    } catch (_: Exception) {
        // WhatsApp not installed, ignore silently
    }
}

// ═══════════════════════════════════════════════════════════════
// FEATURED REELS SECTION

