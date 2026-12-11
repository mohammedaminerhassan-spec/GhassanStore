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
    val colors = LocalAppColors.current
    val allMerchants by viewModel.allMerchants.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val followingIds by viewModel.followingIds.collectAsStateWithLifecycle()
    var searchQuery by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var selectedTab by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    // Filter/sort off the main thread (produceState on Default): was a
    // composition-time remember over the whole merchant list. (Paging to a
    // MerchantStore-backed source remains a note for the data shard — the
    // local list is already windowed below via visibleMerchantLimit.)
    val filteredMerchants by produceState(
        initialValue = emptyList<com.example.data.database.MerchantEntity>(),
        allMerchants, searchQuery, selectedTab, currentUser?.id
    ) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val list = allMerchants
                .filter { it.id != currentUser?.id }
                .filter { searchQuery.isEmpty() || it.name.contains(searchQuery, ignoreCase = true) }
            when (selectedTab) {
                1 -> list.sortedByDescending { it.followersCount }
                2 -> list.reversed()
                else -> list
            }
        }
    }
    var merchantsLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(allMerchants) { if (allMerchants.isNotEmpty()) merchantsLoaded = true }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(900)
        merchantsLoaded = true
    }
    val listState = androidx.compose.runtime.saveable.rememberSaveable(saver = androidx.compose.foundation.lazy.LazyListState.Saver) {
        androidx.compose.foundation.lazy.LazyListState()
    }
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
                        // While searching, filter locally only — pulling
                        // more server pages mid-search re-sorts the visible
                        // window under the user.
                        if (searchQuery.isBlank()) viewModel.loadMoreMerchants()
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
                    // Theme-aware hero band: the hard-coded violet gradient
                    // rendered dark even in light mode.
                    Brush.verticalGradient(
                        colors = if (colors.isDark) listOf(
                            Color(0xFF1A0A3D),
                            Color(0xFF2D1B69).copy(alpha = 0.3f),
                            colors.background
                        ) else listOf(
                            colors.surfaceVariant,
                            colors.background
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
                    color = if (colors.isDark) Color.White else colors.onBackground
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
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(48.dp)) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "مسح البحث",
                                    tint = LocalAppColors.current.onSurfaceMuted,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    },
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
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(AppRadius.pill))
                        .background(
                            if (isSelected) Brush.linearGradient(listOf(Purple1, Purple2))
                            else Brush.linearGradient(listOf(
                                LocalAppColors.current.surfaceVariant,
                                LocalAppColors.current.surfaceVariant
                            ))
                        )
                        .clickable { selectedTab = index }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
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
            if (filteredMerchants.isEmpty() && !merchantsLoaded) {
                items(4) {
                    com.example.ui.components.ShimmerEffectHost {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(150.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .shimmerEffect()
                        )
                    }
                }
            }
            items(displayedMerchants, key = { it.id }) { merchant ->
                MerchantCard(
                    merchant = merchant,
                    isFollowing = merchant.id in followingIds,
                    productsCount = merchant.productsCount.coerceAtLeast(0),
                    reelsCount = merchant.reelsCount.coerceAtLeast(0),
                    onFollowToggle = { viewModel.toggleFollow(merchant.id) },
                    onClick = { onMerchantClick(merchant.id) }
                )
            }
            if (filteredMerchants.isEmpty() && merchantsLoaded) {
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
    val colors = LocalAppColors.current
    val avatarUrl = remember(merchant.avatarUri) { com.example.core.util.MediaUtils.resolveMediaUrl(merchant.avatarUri) }
    val coverUrl = remember(merchant.coverUri) { com.example.core.util.MediaUtils.resolveMediaUrl(merchant.coverUri) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, colors.border.copy(alpha = 0.65f))
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(68.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xFF2D1B69), Color(0xFF4C1D95), Color(0xFF1E1B4B))
                        )
                    )
            ) {
                if (coverUrl.isNotBlank()) {
                    AsyncImage(
                        // Non-square cover request (was square thumb crop).
                        model = rememberPosterRequest(coverUrl, 720, 280),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.28f))
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(Purple1, Purple2)))
                            .border(2.dp, colors.surface, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (avatarUrl.isNotBlank()) {
                            AsyncImage(
                                model = rememberThumbRequest(avatarUrl, 192),
                                contentDescription = merchant.name,
                                modifier = Modifier.fillMaxSize().clip(CircleShape),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Text(
                                merchant.name.take(1).uppercase(),
                                fontWeight = FontWeight.Black,
                                color = Color.White,
                                fontSize = 20.sp
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = merchant.name.ifBlank { "متجر" },
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 16.sp,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (merchant.isVerified || merchant.isProfessional) {
                                Icon(
                                    imageVector = Icons.Default.Verified,
                                    contentDescription = null,
                                    tint = Purple1,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        val subtitle = merchant.storeAddress.ifBlank {
                            merchant.storeDescription.ifBlank { "متجر معتمد في Ghassanstore" }
                        }
                        Text(
                            text = subtitle,
                            fontSize = 12.sp,
                            color = colors.onSurfaceMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = onFollowToggle,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isFollowing) colors.surfaceVariant else Purple1,
                            contentColor = if (isFollowing) colors.onSurface else Color.White
                        ),
                        modifier = Modifier.height(48.dp)
                    ) {
                        Text(
                            text = if (isFollowing) "متابَع ✓" else "متابعة",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = colors.border.copy(alpha = 0.5f))
                Spacer(modifier = Modifier.height(10.dp))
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
