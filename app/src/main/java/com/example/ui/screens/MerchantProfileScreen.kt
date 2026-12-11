package com.example.ui.screens
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import java.net.URLEncoder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import androidx.compose.ui.res.painterResource
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ProfileViewModel
import com.example.ui.viewmodel.ReelViewModel
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import com.example.ui.theme.*
import com.example.ui.components.*
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
@Composable
fun MerchantProfileScreen(
    merchantId: String,
    profileViewModel: ProfileViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel(),
    shopViewModel: com.example.ui.viewmodel.ShopViewModel,
    authViewModel: AuthViewModel,
    // productViewModel param deleted: it was never referenced in this screen
    // (grep-zero), but its hiltViewModel() default instantiated it anyway.
    reelViewModel: ReelViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel(),
    onBack: () -> Unit = {},
    onNavigateToMessage: (String, String, String, String) -> Unit = { _, _, _, _ -> },
    onProductClick: (String) -> Unit = {},
    onReelClick: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val user by authViewModel.currentUser.collectAsStateWithLifecycle()
    val merchant by profileViewModel.visitingProfile.collectAsStateWithLifecycle()
    val profileLoading by profileViewModel.isProfileLoading.collectAsStateWithLifecycle()
    var isCreatingChat by remember { mutableStateOf(false) }
    LaunchedEffect(merchantId) {
        profileViewModel.visitMerchantProfile(merchantId)
    }
    if (merchant == null) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            if (profileLoading) {
                CircularProgressIndicator(color = Color(0xFF7C3AED))
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = if (lang == AppLanguage.ENGLISH) "Store unavailable" else "المتجر غير متوفر",
                        color = LocalAppColors.current.onBackground,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (lang == AppLanguage.ENGLISH) "Check your connection or try again later." else "تحقق من الاتصال أو حاول مرة أخرى",
                        color = LocalAppColors.current.onSurfaceMuted
                    )
                    Button(
                        onClick = { profileViewModel.visitMerchantProfile(merchantId) },
                        colors = ButtonDefaults.buttonColors(containerColor = Brand)
                    ) {
                        Text(if (lang == AppLanguage.ENGLISH) "Retry" else "إعادة المحاولة")
                    }
                    TextButton(onClick = onBack) {
                        Text(if (lang == AppLanguage.ENGLISH) "Back" else "رجوع")
                    }
                }
            }
        }
        return
    }
    val visitingProductsState by profileViewModel.visitingProducts.collectAsStateWithLifecycle()
    val visitingReelsState by profileViewModel.visitingReels.collectAsStateWithLifecycle()
    val hasMoreVisitingProducts by profileViewModel.hasMoreVisitingProducts.collectAsStateWithLifecycle()
    val hasMoreVisitingReels by profileViewModel.hasMoreVisitingReels.collectAsStateWithLifecycle()
    val cachedMerchantReels by remember(merchantId) {
        shopViewModel.recentReelsForMerchant(merchantId, limit = 100)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    // ProductEntity has no persisted moderation-visibility flag. For public stores,
    // show only server-approved pages; never merge potentially pending local rows.
    val activeProducts = remember(visitingProductsState) {
        visitingProductsState.filter { it.merchantId == merchantId }
            .distinctBy { it.id }.sortedByDescending { it.dateAdded }
    }
    val activeReels = remember(visitingReelsState, cachedMerchantReels) {
        (visitingReelsState + cachedMerchantReels).filter { it.merchantId == merchantId }
            .distinctBy { it.id }.sortedByDescending { it.dateAdded }
    }
    var selectedSubTab by androidx.compose.runtime.saveable.rememberSaveable(merchantId) { mutableIntStateOf(0) }
    val productGridState = androidx.compose.runtime.saveable.rememberSaveable(
        saver = androidx.compose.foundation.lazy.grid.LazyGridState.Saver
    ) { androidx.compose.foundation.lazy.grid.LazyGridState() }
    val reelGridState = androidx.compose.runtime.saveable.rememberSaveable(
        saver = androidx.compose.foundation.lazy.grid.LazyGridState.Saver
    ) { androidx.compose.foundation.lazy.grid.LazyGridState() }

    val followingIds by shopViewModel.followingIds.collectAsStateWithLifecycle()
    val isFollowing = merchantId in followingIds
    LaunchedEffect(selectedSubTab, merchantId, hasMoreVisitingProducts) {
        if (selectedSubTab == 0) {
            androidx.compose.runtime.snapshotFlow {
                val info = productGridState.layoutInfo
                val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
                info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 5
            }.distinctUntilChanged().filter { it }.collect {
                if (hasMoreVisitingProducts) profileViewModel.loadMoreVisitingProducts()
            }
        }
    }
    LaunchedEffect(selectedSubTab, merchantId, hasMoreVisitingReels) {
        if (selectedSubTab == 1) {
            androidx.compose.runtime.snapshotFlow {
                val info = reelGridState.layoutInfo
                val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
                info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 5
            }.distinctUntilChanged().filter { it }.collect {
                if (hasMoreVisitingReels) profileViewModel.loadMoreVisitingReels()
            }
        }
    }
    val context = LocalContext.current
    // TODO(backend): merchant response_time/payment_info fields do not exist
    // yet; the response/payment rows used to read device-local prefs (always
    // "غير محدد" on a visitor's device). Re-add when the server exposes them.
    val verifiedMerchantName = merchant?.name ?: "التاجر المغربي"
    // Bind the badge to the merchant's real verification/subscription state
    // instead of claiming every visited store is a certified seller.
    val isVerifiedMerchant = merchant?.isVerified == true
    val merchantBadgeText = when {
        isVerifiedMerchant -> if (lang == AppLanguage.ENGLISH) "Verified seller" else "بائع معتمد"
        merchant?.hasSubscription == true -> if (lang == AppLanguage.ENGLISH) "Premium seller" else "تاجر مميز"
        else -> if (lang == AppLanguage.ENGLISH) "Seller" else "تاجر"
    }
    val likedReelIds by reelViewModel.likedReelIds.collectAsStateWithLifecycle()
    if (profileLoading) {
        SkeletonProfileScreen()
        return
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        // Back affordance (was: no way back except system gesture).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "رجوع",
                    tint = LocalAppColors.current.onBackground
                )
            }
            Text(
                text = verifiedMerchantName,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = LocalAppColors.current.onBackground
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val avatarUrl = merchant?.avatarUri ?: ""
            Box(
                modifier = Modifier
                    .size(86.dp)
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF3B82F6), Color(0xFF6366F1))
                        ),
                        CircleShape
                    )
                    .padding(3.dp)
                    .background(LocalAppColors.current.background, CircleShape)
                    .padding(3.dp)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (avatarUrl.isNotBlank()) {
                    AsyncImage(
                        model = rememberThumbRequest(
                            com.example.core.util.MediaUtils.resolveMediaUrl(avatarUrl), 256
                        ),
                        placeholder = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                        error = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                        contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Text(
                        verifiedMerchantName.take(1).uppercase(),
                        color = Color.White,
                        fontWeight = FontWeight.Black,
                        fontSize = 28.sp
                    )
                }
            }
            Spacer(modifier = Modifier.width(24.dp))
            val liveFollowers by profileViewModel.visitorFollowers.collectAsStateWithLifecycle()
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                ProfileStat("${merchant?.productsCount ?: activeProducts.size}", if (lang == AppLanguage.ENGLISH) "Products" else "منتجات")
                ProfileStat("$liveFollowers", if (lang == AppLanguage.ENGLISH) "Followers" else "متابعون")
                // MerchantEntity has no "following" count. Show the real reels
                // count rather than a fabricated zero.
                ProfileStat("${merchant?.reelsCount ?: activeReels.size}", if (lang == AppLanguage.ENGLISH) "Reels" else "ريلز")
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(verifiedMerchantName, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = LocalAppColors.current.onBackground)
                if (isVerifiedMerchant || merchant?.hasSubscription == true) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .background(
                                // The badge describes THIS merchant, never the
                                // viewer's own subscription.
                                if (merchant?.hasSubscription == true)
                                    Brush.linearGradient(listOf(Color(0xFF7C3AED), Color(0xFF6366F1)))
                                else
                                    Brush.linearGradient(listOf(Color(0xFF3B82F6), Color(0xFF2563EB))),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null, tint = Color.White, modifier = Modifier.size(10.dp)
                        )
                    }
                }
            }
            Text(merchantBadgeText, fontSize = 12.sp, color = LocalAppColors.current.success)
            // Real store description only — the hard-coded slogan claimed
            // every visited merchant was "trusted" with no basis.
            val displayBio = merchant?.storeDescription?.takeIf { it.isNotBlank() } ?: "غير محدد"
            Text(
                text = displayBio,
                fontSize = 14.sp,
                color = LocalAppColors.current.onBackground,
                lineHeight = 20.sp
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Following state is visually distinct (outline) instead of the
            // same filled primary as the actionable متابعة state.
            if (isFollowing) {
                com.example.ui.components.SecondaryButton(
                    text = "متابَع ✓",
                    onClick = { shopViewModel.toggleFollow(merchantId) },
                    modifier = Modifier.weight(1f).height(48.dp),
                    icon = Icons.Default.Check
                )
            } else {
                PrimaryButton(
                    text = "متابعة",
                    onClick = { shopViewModel.toggleFollow(merchantId) },
                    modifier = Modifier.weight(1f).height(48.dp),
                    icon = Icons.Default.PersonAdd
                )
            }
            OutlinedButton(
                onClick = {
                    if (isCreatingChat) return@OutlinedButton
                    isCreatingChat = true
                    profileViewModel.createConversation(
                        merchantId,
                        verifiedMerchantName,
                        merchant?.avatarUri ?: ""
                    ) { convId ->
                        isCreatingChat = false
                        if (!convId.isNullOrBlank()) {
                            onNavigateToMessage(
                                convId,
                                merchantId,
                                verifiedMerchantName,
                                merchant?.avatarUri ?: ""
                            )
                        } else {
                            Toast.makeText(context, "حدث خطأ أثناء إنشاء المحادثة", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                modifier = Modifier.weight(1f).height(48.dp),
                enabled = !isCreatingChat,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = LocalAppColors.current.onBackground
                ),
                border = androidx.compose.foundation.BorderStroke(1.dp, LocalAppColors.current.border)
            ) {
                if (isCreatingChat) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), color = LocalAppColors.current.onBackground, strokeWidth = 2.dp)
                } else {
                    Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (lang == AppLanguage.ENGLISH) "Message" else "رسالة", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(LocalAppColors.current.surfaceVariant)
                .height(48.dp)
        ) {
            ProfileTab(icon = Icons.Default.GridOn, label = "منتجات", isSelected = selectedSubTab == 0) { selectedSubTab = 0 }
            ProfileTab(icon = Icons.Default.PlayArrow, label = "ريلز", isSelected = selectedSubTab == 1) { selectedSubTab = 1 }
            ProfileTab(icon = Icons.Default.Storefront, label = "معلومات", isSelected = selectedSubTab == 2) { selectedSubTab = 2 }
        }
        Box(modifier = Modifier.weight(1f)) {
            when (selectedSubTab) {
                0 -> {
                    if (activeProducts.isEmpty() && profileLoading) {
                        com.example.ui.components.ShimmerEffectHost {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                items(9) {
                                    Box(
                                        modifier = Modifier
                                            .aspectRatio(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .shimmerEffect()
                                    )
                                }
                            }
                        }
                    } else if (activeProducts.isEmpty()) {
                        EmptyTabPlaceholder(text = if (lang == AppLanguage.ENGLISH) "No products yet" else "لا توجد منتجات بعد", icon = Icons.Default.Inventory2)
                    } else {
                        LazyVerticalGrid(
                            state = productGridState,
                            columns = GridCells.Fixed(3),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(activeProducts, key = { it.id }) { product ->
                                ProductProfileThumbnail(product = product, onClick = { onProductClick(product.id) })
                            }
                        }
                    }
                }
                1 -> {
                    if (activeReels.isEmpty() && profileLoading) {
                        com.example.ui.components.ShimmerEffectHost {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                items(9) {
                                    Box(
                                        modifier = Modifier
                                            .aspectRatio(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .shimmerEffect()
                                    )
                                }
                            }
                        }
                    } else if (activeReels.isEmpty()) {
                        EmptyTabPlaceholder(text = if (lang == AppLanguage.ENGLISH) "No reels yet" else "لا توجد ريلز بعد", icon = Icons.Default.PlayCircle)
                    } else {
                        LazyVerticalGrid(
                            state = reelGridState,
                            columns = GridCells.Fixed(3),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(activeReels, key = { it.id }) { reel ->
                                ReelProfileThumbnail(
                                    reel = reel,
                                    showLike = true,
                                    isLiked = reel.id in likedReelIds,
                                    onToggleLike = { reelViewModel.toggleLike(reel.id, null) },
                                    square = true,
                                    onClick = { onReelClick(reel.id) }
                                )
                            }
                        }
                    }
                }
                2 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        GsCard(modifier = Modifier.fillMaxWidth(), containerColor = LocalAppColors.current.surfaceVariant) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(
                                    "معلومات المتجر — $verifiedMerchantName",
                                    color = LocalAppColors.current.onBackground,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                                HorizontalDivider(color = LocalAppColors.current.border.copy(alpha = 0.3f))
                                val displayPhone = merchant?.phone?.takeIf { it.isNotBlank() } ?: "غير محدد"
                                StoreInfoRow(
                                    icon = Icons.Default.Phone,
                                    label = "رقم الهاتف (واتساب)",
                                    value = displayPhone,
                                    tint = Color(0xFF25D366),
                                    onClick = if (displayPhone == "غير محدد") null else ({
                                        // WhatsApp deep link with resolveActivity
                                        // guard; falls back to a tel: dialer.
                                        val digits = displayPhone.filter { it.isDigit() }
                                        if (digits.isNotBlank()) {
                                            val waIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits"))
                                            if (waIntent.resolveActivity(context.packageManager) != null) {
                                                context.startActivity(waIntent)
                                            } else {
                                                val telIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$digits"))
                                                if (telIntent.resolveActivity(context.packageManager) != null) {
                                                    context.startActivity(telIntent)
                                                }
                                            }
                                        }
                                    })
                                )
                                merchant?.storeResponseTime?.takeIf { it.isNotBlank() }?.let { resp ->
                                    StoreInfoRow(Icons.Default.Schedule, "وقت الاستجابة المعتاد", resp, Color(0xFFF59E0B))
                                }
                                merchant?.storePaymentInfo?.takeIf { it.isNotBlank() }?.let { pay ->
                                    StoreInfoRow(Icons.Default.AccountBalanceWallet, "طرق الدفع", pay, Color(0xFF8B5CF6))
                                }
                                StoreInfoRow(Icons.Default.VerifiedUser, "حالة الحساب", merchantBadgeText, Color(0xFF3B82F6))
                            }
                        }
                    }
                }
            }
        }
    }
}
@Composable
private fun ProfileStat(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = LocalAppColors.current.onBackground)
        Text(label, fontSize = 11.sp, color = LocalAppColors.current.onSurfaceMuted)
    }
}
@Composable
private fun RowScope.ProfileTab(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .selectable(
                selected = isSelected,
                onClick = onClick,
                role = androidx.compose.ui.semantics.Role.Tab
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = label, tint = if (isSelected) BrandLight else LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(22.dp))
            Text(
                text = label,
                fontSize = 10.sp,
                color = if (isSelected) BrandLight else LocalAppColors.current.onSurfaceMuted,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
            )
            if (isSelected) Box(modifier = Modifier.padding(top = 2.dp).width(32.dp).height(2.dp).background(BrandLight, RoundedCornerShape(1.dp)))
        }
    }
}
@Composable
private fun StoreInfoRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String,
    tint: Color,
    onClick: (() -> Unit)? = null
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = if (onClick != null) Modifier.fillMaxWidth().clickable { onClick() } else Modifier
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Column {
            Text(label, fontSize = 11.sp, color = LocalAppColors.current.onSurfaceMuted)
            Text(value, fontSize = 13.sp, color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Medium)
        }
    }
}
