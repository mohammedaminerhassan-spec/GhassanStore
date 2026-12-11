package com.example.ui.screens
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
import com.example.ui.components.*
import kotlinx.coroutines.launch
import com.example.ui.theme.*
import com.example.core.localization.Localization
import androidx.lifecycle.compose.collectAsStateWithLifecycle
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoritesScreen(
    viewModel: com.example.ui.viewmodel.ShopViewModel,
    authViewModel: com.example.ui.viewmodel.AuthViewModel,
    onNavigateBack: () -> Unit,
    onProductClick: (String) -> Unit,
    onReelClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val favoriteProducts by viewModel.favoriteProducts.collectAsStateWithLifecycle()
    val savedReels by viewModel.savedReels.collectAsStateWithLifecycle()
    var selectedTab by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // hasLoaded: WhileSubscribed flows start at emptyList, so an empty list
    // alone cannot distinguish "still loading" from "genuinely empty" —
    // show skeleton rows until the first real emission (or a short timeout).
    var productsLoaded by remember { mutableStateOf(false) }
    var reelsLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(favoriteProducts) { if (favoriteProducts.isNotEmpty()) productsLoaded = true }
    LaunchedEffect(savedReels) { if (savedReels.isNotEmpty()) reelsLoaded = true }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(900)
        productsLoaded = true
        reelsLoaded = true
    }
    fun removeWithUndo(id: String, label: String, toggle: () -> Unit) {
        toggle()
        scope.launch {
            val result = snackbarHostState.showSnackbar(
                message = "تمت الإزالة من $label",
                actionLabel = "تراجع",
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) toggle()
        }
    }
    val tabs = listOf(
        Localization.getString("products", lang),
        Localization.getString("reels", lang)
    )
    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = LocalAppColors.current.background
    ) { innerPadding ->
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .background(LocalAppColors.current.background)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(if (LocalAppColors.current.isDark) Color(0xFF1A0A3D) else LocalAppColors.current.surfaceVariant, LocalAppColors.current.background)
                    )
                )
                .padding(AppSpacing.lg)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onNavigateBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "رجوع",
                        tint = LocalAppColors.current.onBackground
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = Localization.getString("nav_favorites", lang),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = LocalAppColors.current.onBackground
                )
            }
        }
        TabRow(
            selectedTabIndex = selectedTab,
            containerColor = LocalAppColors.current.surface,
            contentColor = BrandLight
        ) {
            tabs.forEachIndexed { index, title ->
                Tab(
                    selected = selectedTab == index,
                    onClick = { selectedTab = index },
                    text = {
                        Text(
                            text = title,
                            fontWeight = if (selectedTab == index) FontWeight.Bold else FontWeight.Normal
                        )
                    },
                    selectedContentColor = BrandLight,
                    unselectedContentColor = LocalAppColors.current.onSurfaceMuted
                )
            }
        }
        when (selectedTab) {
            0 -> {
                if (favoriteProducts.isEmpty() && !productsLoaded) {
                    ShimmerEffectHost {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(AppSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                        ) {
                            items(4) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(86.dp)
                                        .clip(RoundedCornerShape(AppRadius.lg))
                                        .shimmerEffect()
                                )
                            }
                        }
                    }
                } else if (favoriteProducts.isEmpty()) {
                    EmptyFavoritesState(
                        icon = Icons.Outlined.FavoriteBorder,
                        message = Localization.getString("no_favorites", lang)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(AppSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                    ) {
                        items(favoriteProducts, key = { it.id }) { product ->
                            FavoriteProductCard(
                                product = product,
                                onClick = { onProductClick(product.id) },
                                onRemove = {
                                    removeWithUndo(product.id, "المفضلة") { viewModel.toggleFavoriteProduct(product.id) }
                                }
                            )
                        }
                    }
                }
            }
            1 -> {
                if (savedReels.isEmpty() && !reelsLoaded) {
                    ShimmerEffectHost {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(AppSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                        ) {
                            items(4) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(86.dp)
                                        .clip(RoundedCornerShape(AppRadius.lg))
                                        .shimmerEffect()
                                )
                            }
                        }
                    }
                } else if (savedReels.isEmpty()) {
                    EmptyFavoritesState(
                        icon = Icons.Outlined.BookmarkBorder,
                        message = Localization.getString("no_saved_reels", lang)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(AppSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                    ) {
                        items(savedReels, key = { it.id }) { reel ->
                            SavedReelCard(
                                reel = reel,
                                onClick = { onReelClick(reel.id) },
                                onRemove = {
                                    removeWithUndo(reel.id, "المحفوظات") { viewModel.toggleSavedReel(reel.id) }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
    }
}
@Composable
private fun FavoriteProductCard(
    product: ProductEntity,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        shape = RoundedCornerShape(AppRadius.lg),
        colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.md)
        ) {
            AsyncImage(
                model = rememberThumbRequest(
                    com.example.core.util.MediaUtils.resolveMediaUrl(product.logoUri), 240
                ),
                contentDescription = product.title,
                modifier = Modifier
                    .size(70.dp)
                    .clip(RoundedCornerShape(AppRadius.md)),
                contentScale = ContentScale.Crop,
                placeholder = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder),
                error = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = product.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = LocalAppColors.current.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = remember(product.price, product.currency) {
                        formatPrice(product.price, product.currency)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = BrandLight,
                    fontWeight = FontWeight.Bold
                )
                if (product.category.isNotBlank()) {
                    Text(
                        text = product.category,
                        style = MaterialTheme.typography.labelSmall,
                        color = LocalAppColors.current.onSurfaceMuted
                    )
                }
            }
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Default.Favorite,
                    contentDescription = "إزالة من المفضلة",
                    tint = Color(0xFFFF3B5C),
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}
@Composable
private fun SavedReelCard(
    reel: ReelEntity,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        shape = RoundedCornerShape(AppRadius.lg),
        colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.md)
        ) {
            Box(
                modifier = Modifier
                    .size(70.dp)
                    .clip(RoundedCornerShape(AppRadius.md))
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                if (reel.thumbnailUri.isNotBlank()) {
                    AsyncImage(
                        model = rememberThumbRequest(
                            com.example.core.util.MediaUtils.resolveMediaUrl(reel.thumbnailUri), 240
                        ),
                        contentDescription = reel.description,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        placeholder = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder),
                        error = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_image_placeholder)
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.25f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayCircle,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.size(30.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = reel.description,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = LocalAppColors.current.onBackground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = reel.merchantName,
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalAppColors.current.onSurfaceMuted
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Favorite,
                            contentDescription = null,
                            tint = Color(0xFFFF3B5C),
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "${reel.likesCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = LocalAppColors.current.onSurfaceMuted
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Visibility,
                            contentDescription = null,
                            tint = LocalAppColors.current.onSurfaceMuted,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "${reel.viewsCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = LocalAppColors.current.onSurfaceMuted
                        )
                    }
                }
            }
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Default.Bookmark,
                    contentDescription = "إزالة من المحفوظات",
                    tint = BrandLight,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}
@Composable
private fun EmptyFavoritesState(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    message: String
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(AppSpacing.xl),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AppSpacing.md)
        ) {
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .background(
                        BrandLight.copy(alpha = 0.1f),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = BrandLight.copy(alpha = 0.5f),
                    modifier = Modifier.size(40.dp)
                )
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = LocalAppColors.current.onSurfaceMuted,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
