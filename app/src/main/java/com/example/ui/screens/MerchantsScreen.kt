package com.example.ui.screens
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.data.database.MerchantEntity
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ShopViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
private val Purple1 = Color(0xFF7C3AED)
private val Purple2 = Color(0xFF6366F1)
private val Green1 = Color(0xFF10B981)
private val Blue1 = Color(0xFF3B82F6)
private val Orange1 = Color(0xFFF59E0B)
@Composable
fun MerchantsScreen(
    viewModel: ShopViewModel,
    authViewModel: com.example.ui.viewmodel.AuthViewModel,
    onMerchantClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val allMerchants by viewModel.allMerchants.collectAsStateWithLifecycle()
    val allProducts by viewModel.allProducts.collectAsStateWithLifecycle()
    val allReels by viewModel.allReels.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val followingIds by viewModel.followingIds.collectAsStateWithLifecycle()
    var searchQuery by remember { mutableStateOf("") }
    var selectedTab by remember { mutableIntStateOf(0) }
    val filteredMerchants = remember(allMerchants, searchQuery, selectedTab, currentUser?.id) {
        val list = allMerchants
            .filter { it.id != currentUser?.id }
            .filter { searchQuery.isEmpty() || it.name.contains(searchQuery, ignoreCase = true) }
        when (selectedTab) {
            1 -> list.sortedByDescending { it.followersCount }
            2 -> list.reversed()
            else -> list
        }
    }
    // Aggregate once per Room emission, not once per merchant card.
    val productCountsByMerchant = remember(allProducts) {
        allProducts.asSequence().filter { it.merchantId.isNotBlank() }
            .groupingBy { it.merchantId }.eachCount()
    }
    val reelCountsByMerchant = remember(allReels) {
        allReels.asSequence().filter { it.merchantId.isNotBlank() }
            .groupingBy { it.merchantId }.eachCount()
    }
    val listState = rememberLazyListState()
    var visibleMerchantLimit by remember(searchQuery, selectedTab) { mutableIntStateOf(40) }
    var lastPrefetchKey by remember(searchQuery, selectedTab) { mutableStateOf("") }
    val displayedMerchants = remember(filteredMerchants, visibleMerchantLimit) {
        filteredMerchants.take(visibleMerchantLimit)
    }
    LaunchedEffect(listState, filteredMerchants.size, visibleMerchantLimit) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { lastVisible ->
                val window = minOf(visibleMerchantLimit, filteredMerchants.size)
                if (window > 0 && lastVisible >= window - 6) {
                    val key = "$window:${filteredMerchants.size}"
                    if (key != lastPrefetchKey) {
                        lastPrefetchKey = key
                        if (visibleMerchantLimit <= filteredMerchants.size) {
                            visibleMerchantLimit += 40
                        }
                        viewModel.loadMoreMerchants()
                    }
                }
            }
    }
    LaunchedEffect(searchQuery, selectedTab) {
        listState.scrollToItem(0)
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF1A0A3D),
                            Color(0xFF2D1B69).copy(alpha = 0.3f),
                            LocalAppColors.current.background
                        )
                    )
                )
                .padding(top = 40.dp, start = 16.dp, end = 16.dp, bottom = 12.dp)
        ) {
            Column {
                Text(
                    "المتاجر",
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 24.sp,
                    color = Color.White
                )
                Text(
                    "استكشف التجار والمحلات",
                    color = LocalAppColors.current.onSurfaceMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.sm)
                .shadow(2.dp, RoundedCornerShape(AppRadius.md))
                .clip(RoundedCornerShape(AppRadius.md))
                .background(LocalAppColors.current.surfaceVariant)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = AppSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Icon(Icons.Rounded.Search, contentDescription = "بحث", tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(20.dp))
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("ابحث عن متجر...", fontSize = 14.sp, color = LocalAppColors.current.onSurfaceMuted) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedBorderColor = Color.Transparent,
                        focusedBorderColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedContainerColor = Color.Transparent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("الكل", "الأكثر متابعة", "الجدد").forEachIndexed { index, label ->
                val isSelected = selectedTab == index
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(AppRadius.pill))
                        .background(
                            if (isSelected) Brush.linearGradient(listOf(Purple1, Purple2))
                            else Brush.linearGradient(listOf(
                                LocalAppColors.current.surfaceVariant,
                                LocalAppColors.current.surfaceVariant
                            ))
                        )
                        .clickable { selectedTab = index }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        label,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) Color.White else LocalAppColors.current.onSurfaceMuted
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(displayedMerchants, key = { it.id }) { merchant ->
                MerchantCard(
                    merchant = merchant,
                    isFollowing = merchant.id in followingIds,
                    productsCount = productCountsByMerchant[merchant.id] ?: 0,
                    reelsCount = reelCountsByMerchant[merchant.id] ?: 0,
                    onFollowToggle = { viewModel.toggleFollow(merchant.id) },
                    onClick = { onMerchantClick(merchant.id) }
                )
            }
            if (filteredMerchants.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(40.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                Icons.Rounded.Storefront,
                                contentDescription = "لا توجد متاجر",
                                tint = LocalAppColors.current.onSurfaceMuted,
                                modifier = Modifier.size(48.dp)
                            )
                            Spacer(modifier = Modifier.height(AppSpacing.md))
                            Text(
                                "لا توجد متاجر بعد",
                                color = LocalAppColors.current.onSurfaceMuted,
                                fontSize = 16.sp
                            )
                        }
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(80.dp)) }
        }
    }
}
@Composable
private fun MerchantCard(
    merchant: MerchantEntity,
    isFollowing: Boolean,
    productsCount: Int,
    reelsCount: Int,
    onFollowToggle: () -> Unit,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(24.dp), spotColor = Purple1.copy(alpha = 0.5f))
            .clip(RoundedCornerShape(24.dp))
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        LocalAppColors.current.surfaceVariant,
                        LocalAppColors.current.surface
                    )
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    colors = listOf(Color.White.copy(alpha = 0.15f), Color.Transparent)
                ),
                shape = RoundedCornerShape(24.dp)
            )
            .clickable { onClick() }
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .shadow(8.dp, CircleShape, spotColor = Purple2.copy(alpha = 0.5f))
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(listOf(Purple1, Purple2))
                        )
                        .border(2.dp, Brush.linearGradient(listOf(Color.White.copy(alpha = 0.5f), Color.Transparent)), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (merchant.avatarUri.isNotBlank()) {
                        AsyncImage(
                            model = merchant.avatarUri,
                            contentDescription = merchant.name,
                            modifier = Modifier.fillMaxSize().clip(CircleShape),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Text(
                            merchant.name.take(1).uppercase(),
                            fontWeight = FontWeight.Black,
                            color = Color.White,
                            fontSize = 22.sp
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        merchant.name,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = LocalAppColors.current.onBackground
                    )
                    Text(
                        merchant.email,
                        fontSize = 12.sp,
                        color = LocalAppColors.current.onSurfaceMuted
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(AppRadius.sm))
                        .then(
                            if (isFollowing) Modifier.background(LocalAppColors.current.surfaceHigh)
                            else Modifier.background(Brush.linearGradient(listOf(Purple1, Purple2)))
                        )
                        .clickable { onFollowToggle() }
                        .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.sm)
                ) {
                    Text(
                        if (isFollowing) "متابَع" else "متابعة",
                        color = if (isFollowing) LocalAppColors.current.onSurfaceMuted else Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                StatItem("المنتجات", "$productsCount", Blue1)
                StatItem("الريلز", "$reelsCount", Purple1)
                StatItem("المتابعون", "${merchant.followersCount}", Green1)
            }
        }
    }
}
@Composable
private fun StatItem(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value,
            fontSize = 18.sp,
            fontWeight = FontWeight.ExtraBold,
            color = color
        )
        Text(
            label,
            fontSize = 11.sp,
            color = LocalAppColors.current.onSurfaceMuted
        )
    }
}
