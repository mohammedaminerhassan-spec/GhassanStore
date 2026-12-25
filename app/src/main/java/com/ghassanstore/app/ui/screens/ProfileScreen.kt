package com.ghassanstore.app.ui.screens
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.ghassanstore.app.core.localization.AppLanguage
import com.ghassanstore.app.ui.components.*
import com.ghassanstore.app.ui.theme.*
import com.ghassanstore.app.ui.viewmodel.AuthViewModel
import com.ghassanstore.app.ui.viewmodel.ProductViewModel
import com.ghassanstore.app.ui.viewmodel.ProfileViewModel
import com.ghassanstore.app.ui.viewmodel.ReelViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import androidx.core.net.toUri
@Composable
fun ProfileScreen(
    modifier: Modifier = Modifier,
    profileViewModel: ProfileViewModel = hiltViewModel(),
    authViewModel: AuthViewModel = hiltViewModel(),
    productViewModel: ProductViewModel = hiltViewModel(),
    reelViewModel: ReelViewModel = hiltViewModel(),
    onNavigateToSettings: () -> Unit = {},
    onProductClick: (String) -> Unit = {},
    onReelClick: (String) -> Unit = {},
    onNavigateToAddProduct: () -> Unit = {},
    onNavigateToReelEditor: () -> Unit = {},
    onNavigateToProfessionalMode: (() -> Unit)? = null
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val user by authViewModel.currentUser.collectAsStateWithLifecycle()
    val isPremium by profileViewModel.isPremium.collectAsStateWithLifecycle()
    val subscriptionTier by profileViewModel.subscriptionTier.collectAsStateWithLifecycle()
    val profileLoading by profileViewModel.isProfileLoading.collectAsStateWithLifecycle()
    val isUpdatingProfile by profileViewModel.isUpdatingProfile.collectAsStateWithLifecycle()
    val merchantProducts by productViewModel.merchantProducts.collectAsStateWithLifecycle()
    val merchantReels by reelViewModel.merchantReels.collectAsStateWithLifecycle()
    val visitingProducts by profileViewModel.visitingProducts.collectAsStateWithLifecycle()
    val visitingReels by profileViewModel.visitingReels.collectAsStateWithLifecycle()
    val hasMoreVisitingProducts by profileViewModel.hasMoreVisitingProducts.collectAsStateWithLifecycle()
    val hasMoreVisitingReels by profileViewModel.hasMoreVisitingReels.collectAsStateWithLifecycle()
    LaunchedEffect(user?.id) {
        val id = user?.id.orEmpty()
        if (id.isBlank()) {
            productViewModel.loadMerchantProducts("")
            reelViewModel.clearMerchantReels()
            profileViewModel.clearVisitingProfile()
        } else {
            productViewModel.loadMerchantProducts(id)
            reelViewModel.loadReelsByMerchant(id)
            profileViewModel.visitMerchantProfile(id)
        }
    }
    val activeProducts = remember(merchantProducts, visitingProducts, user) {
        (visitingProducts + merchantProducts)
            .filter { it.merchantId == (user?.id ?: "") }
            .distinctBy { it.id }
            .sortedByDescending { it.dateAdded }
    }
    val activeReels = remember(merchantReels, visitingReels, user) {
        (visitingReels + merchantReels)
            .filter { it.merchantId == (user?.id ?: "") }
            .distinctBy { it.id }
            .sortedByDescending { it.dateAdded }
    }
    var selectedSubTab by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    var gridsSettled by remember(user?.id) { mutableStateOf(false) }
    LaunchedEffect(user?.id) {
        kotlinx.coroutines.delay(600)
        gridsSettled = true
    }
    val productGridState = androidx.compose.runtime.saveable.rememberSaveable(
        saver = androidx.compose.foundation.lazy.grid.LazyGridState.Saver
    ) { androidx.compose.foundation.lazy.grid.LazyGridState() }
    val reelGridState = androidx.compose.runtime.saveable.rememberSaveable(
        saver = androidx.compose.foundation.lazy.grid.LazyGridState.Saver
    ) { androidx.compose.foundation.lazy.grid.LazyGridState() }
    LaunchedEffect(selectedSubTab, user?.id, hasMoreVisitingProducts, activeProducts.size) {
        if (selectedSubTab == 0) {
            androidx.compose.runtime.snapshotFlow {
                val info = productGridState.layoutInfo
                val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
                info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 5
            }.distinctUntilChanged().collect { nearEnd ->
                if (!nearEnd) return@collect
                var attempts = 0
                while (attempts < 3) {
                    profileViewModel.loadMoreVisitingProducts()
                    attempts++
                    kotlinx.coroutines.delay(800)
                    val info = productGridState.layoutInfo
                    val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
                    if (!(info.totalItemsCount > 0 && last >= info.totalItemsCount - 5)) break
                }
            }
        }
    }
    LaunchedEffect(selectedSubTab, user?.id, hasMoreVisitingReels, activeReels.size) {
        if (selectedSubTab == 1) {
            androidx.compose.runtime.snapshotFlow {
                val info = reelGridState.layoutInfo
                val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
                info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 5
            }.distinctUntilChanged().collect { nearEnd ->
                if (!nearEnd) return@collect
                var attempts = 0
                while (attempts < 3) {
                    profileViewModel.loadMoreVisitingReels()
                    attempts++
                    kotlinx.coroutines.delay(800)
                    val info = reelGridState.layoutInfo
                    val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
                    if (!(info.totalItemsCount > 0 && last >= info.totalItemsCount - 5)) break
                }
            }
        }
    }
    var showEditSheet by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val verifiedMerchantName = user?.name ?: "حسابك"
    val merchantBadgeText = if (isPremium) {
        if (subscriptionTier.isGold) "✦ بائع ذهبي" else "✓ بائع مميز"
    } else null
    if (profileLoading) {
        SkeletonProfileScreen()
        return
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(LocalAppColors.current.background)
                .padding(horizontal = 20.dp)
                .padding(top = 20.dp, bottom = 16.dp)
        ) {
            Column {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(88.dp)
                        .clip(RoundedCornerShape(AppRadius.lg))
                        .background(Brush.linearGradient(listOf(Brand.copy(alpha = 0.55f), LocalAppColors.current.surfaceVariant)))
                ) {
                    val coverUrl = user?.coverUri ?: ""
                    if (coverUrl.isNotBlank()) {
                        AsyncImage(
                            model = ImageRequest.Builder(LocalContext.current).data(coverUrl).crossfade(true).size(1024, 512).build(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val avatarUrl = user?.avatarUri ?: ""
                    val avatarLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                        uri?.let { profileViewModel.updateProfile(user?.name ?: "", user?.phone ?: "", it.toString(), user?.coverUri ?: "") }
                    }
                    Box(modifier = Modifier.size(88.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .border(2.dp, Brand.copy(alpha = 0.6f), CircleShape)
                                .padding(3.dp)
                                .clip(CircleShape)
                                .background(LocalAppColors.current.surfaceVariant, CircleShape)
                                .semantics {
                                    role = androidx.compose.ui.semantics.Role.Button
                                    contentDescription = "تغيير الصورة الشخصية"
                                }
                                .clickable { avatarLauncher.launch("image/*") },
                            contentAlignment = Alignment.Center
                        ) {
                            if (avatarUrl.isNotBlank()) {
                                AsyncImage(
                                    model = ImageRequest.Builder(LocalContext.current).data(avatarUrl).crossfade(true).size(256, 256).build(),
                                    placeholder = painterResource(id = com.ghassanstore.app.R.drawable.ic_image_placeholder),
                                    error = painterResource(id = com.ghassanstore.app.R.drawable.ic_image_placeholder),
                                    contentDescription = verifiedMerchantName, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            } else {
                                Text(
                                    verifiedMerchantName.take(1).uppercase(),
                                    color = Brand,
                                    fontWeight = FontWeight.Black,
                                    fontSize = 28.sp
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(26.dp)
                                .background(Brand, CircleShape)
                                .border(2.dp, LocalAppColors.current.background, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.CameraAlt, null, tint = Color.White, modifier = Modifier.size(13.dp))
                        }
                    }
                    Spacer(Modifier.width(20.dp))
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        if (user?.isProfessional == true) {
                            ProfileStatBig(user?.productsCount?.toString() ?: "—", if (lang == AppLanguage.ENGLISH) "Products" else "منتجات")
                        }
                        ProfileStatBig(user?.followersCount?.toString() ?: "—", if (lang == AppLanguage.ENGLISH) "Followers" else "متابعون")
                        if (user?.isProfessional == true) {
                            ProfileStatBig(user?.reelsCount?.toString() ?: "—", if (lang == AppLanguage.ENGLISH) "Reels" else "ريلز")
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        verifiedMerchantName,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = LocalAppColors.current.onSurface
                    )
                    if (isPremium) {
                        Icon(
                            imageVector = if (subscriptionTier.isGold) Icons.Default.EmojiEvents else Icons.Default.Verified,
                            contentDescription = merchantBadgeText ?: "",
                            tint = if (subscriptionTier.isGold) Warning else Brand,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                merchantBadgeText?.let { badge ->
                    Text(
                        badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = Success
                    )
                }
                if (user != null) {
                    Spacer(Modifier.height(4.dp))
                    com.ghassanstore.app.ui.components.GsBadge(
                        text = if (user?.isProfessional == true) {
                            if (lang == AppLanguage.ENGLISH) "Business account" else "حساب تجاري"
                        } else {
                            if (lang == AppLanguage.ENGLISH) "Personal account" else "حساب شخصي"
                        },
                        color = if (user?.isProfessional == true) Brand else LocalAppColors.current.onSurfaceMuted
                    )
                }
                val savedBio = user?.storeDescription?.takeIf { it.isNotBlank() }
                if (savedBio != null) {
                    Text(
                        text = savedBio,
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalAppColors.current.onSurfaceMuted,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            if (user?.isProfessional == true) {
                                onNavigateToProfessionalMode?.invoke()
                            } else {
                                showEditSheet = true
                            }
                        },
                        shape = RoundedCornerShape(AppRadius.md),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Brand,
                            contentColor = Color.White
                        ),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Icon(Icons.Default.Edit, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (user?.isProfessional == true) {
                                if (lang == AppLanguage.ENGLISH) "Edit Business" else "تعديل الحساب التجاري"
                            } else {
                                if (lang == AppLanguage.ENGLISH) "Edit Profile" else "تعديل الحساب"
                            },
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    OutlinedButton(
                        onClick = { onNavigateToSettings() },
                        shape = RoundedCornerShape(AppRadius.md),
                        border = ButtonDefaults.outlinedButtonBorder(enabled = true),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = LocalAppColors.current.onBackground
                        ),
                        modifier = Modifier.size(48.dp),
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Icon(Icons.Default.Settings, null, modifier = Modifier.size(20.dp))
                    }
                }
                if (user?.isProfessional == true) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = {
                            authViewModel.deactivateProfessionalMode { ok ->
                                Toast.makeText(
                                    context,
                                    if (ok) "تم الرجوع للحساب العادي" else "تعذر تغيير وضع الحساب — تحقق من الاتصال وحاول مرة أخرى",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(AppRadius.md),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = LocalAppColors.current.onSurfaceMuted
                        )
                    ) {
                        Icon(Icons.Default.PersonOutline, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("الرجوع للحساب العادي", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        if (user?.isProfessional == true) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(AppRadius.md))
                .background(LocalAppColors.current.surfaceVariant)
                .padding(4.dp)
        ) {
            ProfileSegmentTab(icon = Icons.Default.GridOn, label = if (lang == AppLanguage.ENGLISH) "Shop" else "المنتجات", isSelected = selectedSubTab == 0, modifier = Modifier.weight(1f)) { selectedSubTab = 0 }
            ProfileSegmentTab(icon = Icons.Default.PlayArrow, label = if (lang == AppLanguage.ENGLISH) "Reels" else "الريلز", isSelected = selectedSubTab == 1, modifier = Modifier.weight(1f)) { selectedSubTab = 1 }
            ProfileSegmentTab(icon = Icons.Default.Storefront, label = if (lang == AppLanguage.ENGLISH) "Store" else "المتجر", isSelected = selectedSubTab == 2, modifier = Modifier.weight(1f)) { selectedSubTab = 2 }
        }
        Box(modifier = Modifier.weight(1f)) {
            AnimatedContent(
                targetState = selectedSubTab,
                transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(200)) },
                label = "profile_tab"
            ) { tab ->
                when (tab) {
                    0 -> {
                        if (activeProducts.isEmpty()) {
                            if (!gridsSettled) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator()
                                }
                            } else EmptyTabPlaceholder(
                                text = if (lang == AppLanguage.ENGLISH) "No products yet" else "لا توجد منتجات بعد",
                                icon = Icons.Default.Inventory2,
                                actionText = if (lang == AppLanguage.ENGLISH) "Add your first product" else "أضف أول منتج",
                                onAction = onNavigateToAddProduct
                            )
                        } else {
                            LazyVerticalGrid(
                                state = productGridState,
                                columns = GridCells.Fixed(3),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(activeProducts, key = { it.id }) { product ->
                                    ProductProfileThumbnail(product = product, onClick = { onProductClick(product.id) })
                                }
                            }
                        }
                    }
                    1 -> {
                        if (activeReels.isEmpty()) {
                            if (!gridsSettled) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator()
                                }
                            } else EmptyTabPlaceholder(
                                text = if (lang == AppLanguage.ENGLISH) "No reels yet" else "لا توجد ريلز بعد",
                                icon = Icons.Default.PlayCircle,
                                actionText = if (lang == AppLanguage.ENGLISH) "Create your first reel" else "أنشئ أول ريلز",
                                onAction = onNavigateToReelEditor
                            )
                        } else {
                            LazyVerticalGrid(
                                state = reelGridState,
                                columns = GridCells.Fixed(3),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(activeReels, key = { it.id }) { reel ->
                                    ReelProfileThumbnail(
                                        reel = reel,
                                        onClick = { onReelClick(reel.id) }
                                    )
                                }
                            }
                        }
                    }
                    else -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            val displayPhone = user?.phone ?: "غير محدد"
                            StoreInfoCard(
                                icon = Icons.Default.Phone,
                                label = "رقم الهاتف (واتساب)",
                                value = displayPhone,
                                tint = Color(0xFF25D366),
                                onClick = {
                                    val digits = displayPhone.filter { it.isDigit() || it == '+' }
                                    if (digits.length >= 6) {
                                        try {
                                            context.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, ("tel:$digits").toUri()))
                                        } catch (_: Exception) {}
                                    }
                                }
                            )
                            user?.storeResponseTime?.takeIf { it.isNotBlank() }?.let { resp ->
                                StoreInfoCard(
                                    icon = Icons.Default.Schedule,
                                    label = "وقت الاستجابة المعتاد",
                                    value = resp,
                                    tint = Color(0xFFF59E0B)
                                )
                            }
                            user?.storePaymentInfo?.takeIf { it.isNotBlank() }?.let { pay ->
                                StoreInfoCard(
                                    icon = Icons.Default.AccountBalanceWallet,
                                    label = "طرق الدفع",
                                    value = pay,
                                    tint = Color(0xFF8B5CF6)
                                )
                            }
                            StoreInfoCard(
                                icon = Icons.Default.VerifiedUser,
                                label = "حالة الحساب",
                                value = merchantBadgeText ?: "حساب عادي",
                                tint = Color(0xFF3B82F6)
                            )
                            if (onNavigateToProfessionalMode != null) {
                                OutlinedButton(
                                    onClick = onNavigateToProfessionalMode,
                                    modifier = Modifier.fillMaxWidth().height(48.dp),
                                    shape = RoundedCornerShape(AppRadius.md)
                                ) {
                                    Icon(Icons.Default.Storefront, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("إعدادات المتجر الاحترافية")
                                }
                            }
                        }
                    }
                }
            }
        }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(AppRadius.lg),
                    color = LocalAppColors.current.surface,
                    border = androidx.compose.foundation.BorderStroke(1.dp, LocalAppColors.current.border)
                ) {
                    Column(Modifier.padding(AppSpacing.lg), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("حساب شخصي", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = LocalAppColors.current.onBackground)
                        Text("تصفح المنتجات والريلز وتواصل مع التجار بحرية. فعّل الوضع الاحترافي لبيع منتجاتك ونشر الريلز.", style = MaterialTheme.typography.bodySmall, color = LocalAppColors.current.onSurfaceMuted)
                    }
                }
                if (onNavigateToProfessionalMode != null) {
                    OutlinedButton(
                        onClick = onNavigateToProfessionalMode,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(AppRadius.md)
                    ) {
                        Icon(Icons.Default.Storefront, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("تفعيل الوضع الاحترافي", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
    if (showEditSheet) {
        EditProfileSheet(
            isSaving = isUpdatingProfile,
            currentName = user?.name ?: "",
            currentPhone = user?.phone ?: "",
            currentResponseTime = user?.storeResponseTime ?: "",
            currentPaymentInfo = user?.storePaymentInfo ?: "",
            onDismiss = { showEditSheet = false },
            onSave = { name, phone, responseTime, paymentInfo ->
                profileViewModel.updateProfile(
                    name, phone, user?.avatarUri ?: "", user?.coverUri ?: "", responseTime, paymentInfo,
                    onDone = { ok ->
                        if (ok) {
                            showEditSheet = false
                            Toast.makeText(context, "✓ تم حفظ التغييرات", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "تعذر حفظ التغييرات — تحقق من الاتصال وحاول مرة أخرى", Toast.LENGTH_LONG).show()
                        }
                    }
                )
            }
        )
    }
}
@Composable
private fun ProfileStatBig(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(value, fontWeight = FontWeight.Black, fontSize = 19.sp, color = LocalAppColors.current.onSurface)
        Text(label, fontSize = 11.sp, color = LocalAppColors.current.onSurfaceMuted)
    }
}
@Composable
private fun RowScope.ProfileSegmentTab(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bgColor = if (isSelected) Brand else Color.Transparent
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(AppRadius.sm),
        color = bgColor,
        modifier = modifier.semantics { selected = isSelected }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Spacer(Modifier.width(6.dp))
            Icon(icon, null, tint = if (isSelected) Color.White else LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(5.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                color = if (isSelected) Color.White else LocalAppColors.current.onSurfaceMuted
            )
            Spacer(Modifier.width(6.dp))
        }
    }
}
@Composable
private fun StoreInfoCard(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String, tint: Color, onClick: (() -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(3.dp, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .background(LocalAppColors.current.surface)
            .border(1.dp, LocalAppColors.current.border.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier.size(42.dp)
                .background(tint.copy(alpha = 0.15f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(21.dp))
        }
        Column {
            Text(label, fontSize = 11.sp, color = LocalAppColors.current.onSurfaceMuted)
            Text(value, fontSize = 14.sp, color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold)
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditProfileSheet(
    currentName: String,
    currentPhone: String,
    currentResponseTime: String = "",
    currentPaymentInfo: String = "",
    isSaving: Boolean = false,
    onDismiss: () -> Unit,
    onSave: (name: String, phone: String, responseTime: String, paymentInfo: String) -> Unit
) {
    var name by androidx.compose.runtime.saveable.rememberSaveable(currentName) { mutableStateOf(currentName) }
    var phone by androidx.compose.runtime.saveable.rememberSaveable(currentPhone) { mutableStateOf(currentPhone) }
    var responseTime by androidx.compose.runtime.saveable.rememberSaveable(currentResponseTime) { mutableStateOf(currentResponseTime) }
    var paymentInfo by androidx.compose.runtime.saveable.rememberSaveable(currentPaymentInfo) { mutableStateOf(currentPaymentInfo) }
    var nameError by remember { mutableStateOf<String?>(null) }
    var phoneError by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LocalAppColors.current.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp)
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                "تعديل الملف الشخصي",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Black,
                color = LocalAppColors.current.onBackground
            )
            GsTextField(
                value = name,
                onValueChange = { name = it; nameError = null },
                label = "الاسم الكامل / اسم المتجر",
                modifier = Modifier.fillMaxWidth(),
                isError = nameError != null,
                errorText = nameError
            )
            GsTextField(
                value = phone,
                onValueChange = { phone = it; phoneError = null },
                label = "رقم الهاتف (واتساب)",
                modifier = Modifier.fillMaxWidth(),
                isError = phoneError != null,
                errorText = phoneError
            )
            GsTextField(value = responseTime, onValueChange = { responseTime = it }, label = "وقت الاستجابة المعتاد (اختياري)", modifier = Modifier.fillMaxWidth())
            GsTextField(value = paymentInfo, onValueChange = { paymentInfo = it }, label = "طرق الدفع (اختياري)", modifier = Modifier.fillMaxWidth())
            PrimaryButton(
                text = "حفظ التغييرات",
                isLoading = isSaving,
                onClick = {
                    if (isSaving) return@PrimaryButton
                    var valid = true
                    if (name.isBlank()) {
                        nameError = "الاسم مطلوب"
                        valid = false
                    }
                    val phoneDigits = phone.filter { it.isDigit() }
                    if (phone.isNotBlank() && phoneDigits.length < 6) {
                        phoneError = "رقم الهاتف قصير جداً"
                        valid = false
                    }
                    if (valid) onSave(name.trim(), phone.trim(), responseTime.trim(), paymentInfo.trim())
                },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
