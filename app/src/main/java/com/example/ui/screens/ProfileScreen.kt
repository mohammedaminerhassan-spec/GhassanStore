package com.example.ui.screens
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
import com.example.core.localization.AppLanguage
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ProductViewModel
import com.example.ui.viewmodel.ProfileViewModel
import com.example.ui.viewmodel.ReelViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
@Composable
fun ProfileScreen(
    profileViewModel: ProfileViewModel = hiltViewModel(),
    authViewModel: AuthViewModel = hiltViewModel(),
    productViewModel: ProductViewModel = hiltViewModel(),
    reelViewModel: ReelViewModel = hiltViewModel(),
    onNavigateToSettings: () -> Unit = {},
    onProductClick: (String) -> Unit = {},
    onReelClick: (String) -> Unit = {},
    onNavigateToAddProduct: () -> Unit = {},
    onNavigateToReelEditor: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val user by authViewModel.currentUser.collectAsStateWithLifecycle()
    val isPremium by profileViewModel.isPremium.collectAsStateWithLifecycle()
    val subscriptionTier by profileViewModel.subscriptionTier.collectAsStateWithLifecycle()
    val profileLoading by profileViewModel.isProfileLoading.collectAsStateWithLifecycle()
    val likedReelIds by reelViewModel.likedReelIds.collectAsStateWithLifecycle()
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
            // Keep recent local/offline items reactive, while a cursor fetches older server pages.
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
    var selectedSubTab by remember { mutableIntStateOf(0) }
    val productGridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val reelGridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    LaunchedEffect(selectedSubTab, user?.id, hasMoreVisitingProducts, activeProducts.size) {
        if (selectedSubTab == 0) {
            androidx.compose.runtime.snapshotFlow {
                val info = productGridState.layoutInfo
                val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
                info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 5
            }.distinctUntilChanged().collect { nearEnd ->
                if (!nearEnd) return@collect
                // Bounded retry: a page that adds no NEW distinct item leaves
                // the grid size (and therefore this effect's keys) unchanged,
                // so the nearEnd trigger would stay latched and paging would
                // stall. loadMoreVisitingProducts() is a no-op when hasMore=false.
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
                // Same bounded retry as the products grid above.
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
    val prefs = remember { context.getSharedPreferences("ghassanstore_settings", android.content.Context.MODE_PRIVATE) }
    val verifiedMerchantName = user?.name ?: "التاجر المغربي"
    val merchantBadgeText = if (isPremium) {
        if (subscriptionTier.isGold) "✦ بائع ذهبي" else "✓ بائع مميز"
    } else "بائع معتمد"
    val storePrefsKey = user?.id ?: ""
    val storeData = remember(storePrefsKey) {
        mutableStateOf(
            Triple(
                prefs.getString("store_bio_$storePrefsKey", null)
                    ?: prefs.getString("merchant_bio_$storePrefsKey", null),
                prefs.getString("store_response_$storePrefsKey", null)
                    ?: prefs.getString("merchant_response_$storePrefsKey", null),
                prefs.getString("store_payment_$storePrefsKey", null)
                    ?: prefs.getString("merchant_payment_$storePrefsKey", null)
            )
        )
    }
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
                // Cover band: gives the profile a storefront identity header
                // instead of starting straight from the avatar on black.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp)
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
                                .clickable { avatarLauncher.launch("image/*") },
                            contentAlignment = Alignment.Center
                        ) {
                            if (avatarUrl.isNotBlank()) {
                                AsyncImage(
                                    model = ImageRequest.Builder(LocalContext.current).data(avatarUrl).crossfade(true).size(256, 256).build(),
                                    placeholder = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                                    error = painterResource(id = com.example.R.drawable.ic_image_placeholder),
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
                        ProfileStatBig("${user?.productsCount ?: activeProducts.size}", if (lang == AppLanguage.ENGLISH) "Products" else "منتجات")
                        ProfileStatBig("${user?.followersCount ?: 0}", if (lang == AppLanguage.ENGLISH) "Followers" else "متابعون")
                        ProfileStatBig("${user?.reelsCount ?: activeReels.size}", if (lang == AppLanguage.ENGLISH) "Reels" else "ريلز")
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
                            contentDescription = merchantBadgeText,
                            tint = if (subscriptionTier.isGold) Warning else Brand,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Text(
                    merchantBadgeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isPremium) Success else LocalAppColors.current.onSurfaceMuted
                )
                val savedBio = storeData.value.first
                Text(
                    text = savedBio ?: "تاجر مغربي موثوق على منصة غسان ستور",
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalAppColors.current.onSurfaceMuted,
                    modifier = Modifier.padding(top = 4.dp)
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { showEditSheet = true },
                        shape = RoundedCornerShape(AppRadius.md),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Brand,
                            contentColor = Color.White
                        ),
                        modifier = Modifier.weight(1f).height(44.dp)
                    ) {
                        Icon(Icons.Default.Edit, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (lang == AppLanguage.ENGLISH) "Edit Profile" else "تعديل الحساب",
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
                        modifier = Modifier.size(44.dp),
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Icon(Icons.Default.Settings, null, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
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
                            EmptyTabPlaceholder(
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
                                    ProductProfileThumbnail(product = product) {
                                        onProductClick(product.id)
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        if (activeReels.isEmpty()) {
                            EmptyTabPlaceholder(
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
                                        likedReelIds = likedReelIds,
                                        onToggleLike = { reelViewModel.toggleLike(it, null) },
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
                                            context.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:$digits")))
                                        } catch (_: Exception) {}
                                    }
                                }
                            )
                            val displayResponse = storeData.value.second ?: "يرد خلال ساعات"
                            StoreInfoCard(
                                icon = Icons.Default.Schedule,
                                label = "أوقات الاستجابة",
                                value = displayResponse,
                                tint = Color(0xFF8B5CF6)
                            )
                            val displayPayment = storeData.value.third ?: "الدفع عند الاستلام / تحويل بنكي"
                            StoreInfoCard(
                                icon = Icons.Default.Payment,
                                label = "طريقة الدفع",
                                value = displayPayment,
                                tint = Color(0xFF10B981)
                            )
                            StoreInfoCard(
                                icon = Icons.Default.VerifiedUser,
                                label = "حالة الحساب",
                                value = merchantBadgeText,
                                tint = Color(0xFF3B82F6)
                            )
                        }
                    }
                }
            }
        }
    }
    if (showEditSheet) {
        EditProfileSheet(
            currentName = user?.name ?: "",
            currentPhone = user?.phone ?: "",
            currentBio = prefs.getString("store_bio_${user?.id}", null)
                ?: prefs.getString("merchant_bio_${user?.id}", null)
                ?: "تاجر مغربي موثوق على منصة غسان ستور",
            currentResponseTime = prefs.getString("store_response_${user?.id}", null)
                ?: prefs.getString("merchant_response_${user?.id}", null)
                ?: "يرد خلال ساعات",
            currentPaymentMethod = prefs.getString("store_payment_${user?.id}", null)
                ?: prefs.getString("merchant_payment_${user?.id}", null)
                ?: "الدفع عند الاستلام / تحويل بنكي آمن",
            onDismiss = { showEditSheet = false },
            onSave = { name, phone, bio, response, payment ->
                profileViewModel.updateProfile(name, phone, user?.avatarUri ?: "", user?.coverUri ?: "")
                prefs.edit()
                    .putString("store_bio_${user?.id}", bio)
                    .putString("store_response_${user?.id}", response)
                    .putString("store_payment_${user?.id}", payment)
                    .apply()
                storeData.value = Triple(bio, response, payment)
                showEditSheet = false
                Toast.makeText(context, "✓ تم حفظ التغييرات", Toast.LENGTH_SHORT).show()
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
            modifier = Modifier.padding(vertical = 9.dp),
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
private fun EmptyTabPlaceholder(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, actionText: String? = null, onAction: (() -> Unit)? = null) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.size(84.dp)
                .background(BrandLight.copy(alpha = 0.10f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = BrandLight, modifier = Modifier.size(38.dp))
        }
        Spacer(Modifier.height(12.dp))
        Text(text, color = LocalAppColors.current.onSurfaceMuted, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        if (actionText != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onAction,
                shape = RoundedCornerShape(AppRadius.md),
                colors = ButtonDefaults.buttonColors(containerColor = Brand),
                modifier = Modifier.height(48.dp)
            ) {
                Text(actionText, fontWeight = FontWeight.Bold)
            }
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
    currentBio: String,
    currentResponseTime: String,
    currentPaymentMethod: String,
    onDismiss: () -> Unit,
    onSave: (name: String, phone: String, bio: String, responseTime: String, paymentMethod: String) -> Unit
) {
    var name by remember { mutableStateOf(currentName) }
    var phone by remember { mutableStateOf(currentPhone) }
    var bio by remember { mutableStateOf(currentBio) }
    var responseTime by remember { mutableStateOf(currentResponseTime) }
    var paymentMethod by remember { mutableStateOf(currentPaymentMethod) }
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
            GsTextField(value = name, onValueChange = { name = it }, label = "الاسم الكامل / اسم المتجر", modifier = Modifier.fillMaxWidth())
            GsTextField(value = phone, onValueChange = { phone = it }, label = "رقم الهاتف (واتساب)", modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                value = bio,
                onValueChange = { bio = it },
                label = { Text("الوصف (البيو)", color = LocalAppColors.current.onSurfaceMuted, fontSize = 13.sp) },
                modifier = Modifier.fillMaxWidth().height(100.dp),
                singleLine = false,
                maxLines = 4,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = BrandLight,
                    unfocusedBorderColor = LocalAppColors.current.border,
                    focusedTextColor = LocalAppColors.current.onBackground,
                    unfocusedTextColor = LocalAppColors.current.onBackground,
                    cursorColor = BrandLight
                )
            )
            Text("طريقة الدفع", fontSize = 13.sp, color = LocalAppColors.current.onSurfaceMuted, fontWeight = FontWeight.Medium)
            val paymentOptions = listOf(
                "الدفع عند الاستلام / تحويل بنكي آمن",
                "الدفع عند الاستلام فقط",
                "تحويل بنكي / PayPal",
                "بيتكوين / USDT"
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                paymentOptions.forEach { option ->
                    val selected = paymentMethod == option
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) BrandLight.copy(alpha = 0.14f) else LocalAppColors.current.surfaceVariant)
                            .border(1.5.dp, if (selected) BrandLight else Color.Transparent, RoundedCornerShape(12.dp))
                            .clickable { paymentMethod = option }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(option, fontSize = 13.sp, color = if (selected) BrandLight else LocalAppColors.current.onBackground, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                        if (selected) Icon(Icons.Default.CheckCircle, null, tint = BrandLight, modifier = Modifier.size(18.dp))
                    }
                }
            }
            Text("وقت الاستجابة", fontSize = 13.sp, color = LocalAppColors.current.onSurfaceMuted, fontWeight = FontWeight.Medium)
            val responseOptions = listOf("يرد فوراً 🟢", "يرد خلال ساعات", "يرد خلال يوم", "يرد خلال أيام")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                responseOptions.forEach { option ->
                    val selected = responseTime == option
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) BrandLight.copy(alpha = 0.18f) else LocalAppColors.current.surfaceVariant)
                            .border(1.5.dp, if (selected) BrandLight else Color.Transparent, RoundedCornerShape(10.dp))
                            .clickable { responseTime = option }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(option, fontSize = 10.sp, color = if (selected) BrandLight else LocalAppColors.current.onSurfaceMuted, textAlign = TextAlign.Center, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            PrimaryButton(
                text = "حفظ التغييرات",
                onClick = { onSave(name, phone, bio, responseTime, paymentMethod) },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
@Composable
private fun ProductProfileThumbnail(
    product: com.example.data.database.ProductEntity,
    onClick: () -> Unit
) {
    val displayImage = remember(product.logoUri, product.imagesUris) {
        val raw = when {
            product.logoUri.isNotBlank() && product.logoUri != "placeholder"
                && product.logoUri != "logo_store" && product.logoUri != "default_logo" -> product.logoUri
            product.imagesUris.isNotBlank() -> product.imagesUris.split(",").firstOrNull()?.trim() ?: ""
            else -> ""
        }
        if (raw.isBlank()) "" else com.example.core.util.MediaUtils.resolveMediaUrl(raw)
    }
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(14.dp))
            .background(LocalAppColors.current.surfaceVariant)
            .clickable { onClick() }
    ) {
        if (displayImage.isBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.linearGradient(listOf(Color(0xFF1E293B), Color(0xFF334155)))),
                contentAlignment = Alignment.Center
            ) {
                Text(product.title.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Black, fontSize = 24.sp)
            }
        } else {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(displayImage).crossfade(true).size(480, 480).build(),
                placeholder = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                error = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                contentDescription = product.title, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(6.dp)
                .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(7.dp))
                .padding(horizontal = 6.dp, vertical = 3.dp)
        ) {
            Text("${product.price.toInt()} ${product.currency}", color = GoldLight, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
    }
}
@Composable
private fun ReelProfileThumbnail(
    reel: com.example.data.database.ReelEntity,
    likedReelIds: Set<String>,
    onToggleLike: (String) -> Unit,
    onClick: () -> Unit
) {
    val isLiked = reel.id in likedReelIds
    val thumbUrl = remember(reel.thumbnailUri, reel.videoUri) {
        val raw = reel.thumbnailUri.takeIf { it.isNotBlank() } ?: reel.videoUri
        if (raw.isBlank()) "" else com.example.core.util.MediaUtils.resolveMediaUrl(raw)
    }
    Box(
        modifier = Modifier
            .aspectRatio(9f / 16f)
            .clip(RoundedCornerShape(AppRadius.sm))
            .background(LocalAppColors.current.surfaceVariant)
            .clickable { onClick() }
    ) {
        if (thumbUrl.isNotBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(thumbUrl).crossfade(true).size(480, 480).build(),
                placeholder = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                error = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Box(modifier = Modifier.fillMaxSize().background(Color(0xFF1E293B)), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.PlayCircle, contentDescription = null, tint = Color.White.copy(alpha = 0.5f), modifier = Modifier.size(32.dp))
            }
        }
        Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)))))
        Column(modifier = Modifier.align(Alignment.BottomStart).padding(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(Icons.Default.Visibility, null, tint = Color.White, modifier = Modifier.size(11.dp))
                Text("${reel.viewsCount}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
        // No heart/play overlays on the owner's own grid: tap opens the reel,
        // the views chip is the only metadata that matters here.
    }
}
@Composable
private fun SkeletonProfileScreen() {
    Column(
        modifier = Modifier.fillMaxSize().background(LocalAppColors.current.background).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        ShimmerPlaceholder(modifier = Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(12.dp)))
        ShimmerPlaceholder(modifier = Modifier.size(80.dp).clip(CircleShape), shape = RoundedCornerShape(40.dp))
        ShimmerPlaceholder(modifier = Modifier.size(width = 150.dp, height = 20.dp), shape = RoundedCornerShape(4.dp))
        ShimmerPlaceholder(modifier = Modifier.size(width = 240.dp, height = 14.dp), shape = RoundedCornerShape(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            ShimmerPlaceholder(modifier = Modifier.weight(1f).height(40.dp), shape = RoundedCornerShape(8.dp))
            ShimmerPlaceholder(modifier = Modifier.weight(1f).height(40.dp), shape = RoundedCornerShape(8.dp))
        }
        Row(horizontalArrangement = Arrangement.SpaceAround, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            repeat(3) { ShimmerPlaceholder(modifier = Modifier.size(width = 60.dp, height = 30.dp), shape = RoundedCornerShape(4.dp)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            repeat(3) { ShimmerPlaceholder(modifier = Modifier.weight(1f).height(100.dp), shape = RoundedCornerShape(8.dp)) }
        }
    }
}
