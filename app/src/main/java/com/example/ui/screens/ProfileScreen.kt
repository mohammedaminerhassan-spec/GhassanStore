package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.hilt.navigation.compose.hiltViewModel
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ProductViewModel
import com.example.ui.viewmodel.ProfileViewModel
import com.example.ui.viewmodel.ReelViewModel

import androidx.lifecycle.compose.collectAsStateWithLifecycle
@Composable
fun ProfileScreen(
    profileViewModel: ProfileViewModel = hiltViewModel(),
    authViewModel: AuthViewModel = hiltViewModel(),
    productViewModel: ProductViewModel = hiltViewModel(),
    reelViewModel: ReelViewModel = hiltViewModel(),
    onNavigateToSettings: () -> Unit = {},
    onProductClick: (String) -> Unit = {},
    onReelClick: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val user by authViewModel.currentUser.collectAsStateWithLifecycle()
    val isPremium by profileViewModel.isPremium.collectAsStateWithLifecycle()
    val subscriptionTier by profileViewModel.subscriptionTier.collectAsStateWithLifecycle()
    // FIX: .value ma kay-recomposich — khass collectAsState bach loading
    // yban w y7eyd mli profile ywjed (isti9lal screen).
    val profileLoading by profileViewModel.isProfileLoading.collectAsStateWithLifecycle()
    val likedReelIds by reelViewModel.likedReelIds.collectAsStateWithLifecycle()

    val allProducts by productViewModel.allProducts.collectAsStateWithLifecycle()
    val allReels by reelViewModel.reels.collectAsStateWithLifecycle()

    val activeProducts = remember(allProducts, user) {
        allProducts.filter { it.merchantId == (user?.id ?: "") }
    }
    val activeReels = remember(allReels, user) {
        allReels.filter { it.merchantId == (user?.id ?: "") }
    }

    var selectedSubTab by remember { mutableIntStateOf(0) }
    var showEditSheet by remember { mutableStateOf(false) }
    var headerVisible by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("ghassanstore_settings", android.content.Context.MODE_PRIVATE) }

    LaunchedEffect(Unit) { headerVisible = true }

    val verifiedMerchantName = user?.name ?: "التاجر المغربي"
    val merchantBadgeText = if (isPremium) {
        if (subscriptionTier.isGold) "✦ بائع ذهبي" else "✓ بائع مميز"
    } else "بائع معتمد"

    if (profileLoading) {
        SkeletonProfileScreen()
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        // ── COVER + HEADER ───────────────────────────────────
        AnimatedVisibility(
            visible = headerVisible,
            enter = fadeIn(tween(500)) + slideInVertically(tween(500)) { -it / 3 }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                if (isPremium && subscriptionTier.isGold) Color(0xFF78350F)
                                else if (isPremium) Color(0xFF2E1065)
                                else Color(0xFF1A0A3D),
                                LocalAppColors.current.background
                            )
                        )
                    )
                    .padding(horizontal = 20.dp)
                    .padding(top = 20.dp, bottom = 16.dp)
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Avatar with premium ring + camera badge
                        val avatarUrl = user?.avatarUri ?: ""
                        val avatarLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                            uri?.let { profileViewModel.updateProfile(user?.name ?: "", user?.phone ?: "", it.toString(), user?.coverUri ?: "") }
                        }
                        Box(modifier = Modifier.size(92.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.linearGradient(
                                            colors = when {
                                                isPremium && subscriptionTier.isGold -> listOf(Warning, Gold)
                                                isPremium -> listOf(BrandLight, Success)
                                                else -> listOf(Accent, Brand)
                                            }
                                        ),
                                        CircleShape
                                    )
                                    .padding(3.dp)
                                    .background(LocalAppColors.current.background, CircleShape)
                                    .padding(3.dp)
                                    .clip(CircleShape)
                                    .clickable { avatarLauncher.launch("image/*") },
                                contentAlignment = Alignment.Center
                            ) {
                                if (avatarUrl.isNotBlank()) {
                                    AsyncImage(
                                        model = ImageRequest.Builder(LocalContext.current).data(avatarUrl).crossfade(true).size(800, 800).build(),
                                        placeholder = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                                        error = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                                        contentDescription = verifiedMerchantName, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                } else {
                                    Text(
                                        verifiedMerchantName.take(1).uppercase(),
                                        color = Color.White,
                                        fontWeight = FontWeight.Black,
                                        fontSize = 30.sp
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(28.dp)
                                    .background(Brush.linearGradient(GradientBrand), CircleShape)
                                    .border(2.dp, LocalAppColors.current.background, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.CameraAlt, null, tint = Color.White, modifier = Modifier.size(14.dp))
                            }
                        }

                        Spacer(Modifier.width(20.dp))

                        // Stats
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            ProfileStatBig("${activeProducts.size}", if (lang == AppLanguage.ENGLISH) "Products" else "منتجات")
                            ProfileStatBig("${user?.followersCount ?: 0}", if (lang == AppLanguage.ENGLISH) "Followers" else "متابعون")
                            ProfileStatBig("${activeReels.size}", if (lang == AppLanguage.ENGLISH) "Reels" else "ريلز")
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // Name + badge + bio
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(verifiedMerchantName, fontWeight = FontWeight.Black, fontSize = 19.sp, color = Color.White)
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .background(
                                    when {
                                        isPremium && subscriptionTier.isGold -> Brush.linearGradient(listOf(Warning, Gold))
                                        isPremium -> Brush.linearGradient(listOf(Brand, Accent))
                                        else -> Brush.linearGradient(listOf(Color(0xFF3B82F6), Color(0xFF2563EB)))
                                    },
                                    CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isPremium && subscriptionTier.isGold) Icons.Default.EmojiEvents else if (isPremium) Icons.Default.Verified else Icons.Default.Check,
                                contentDescription = merchantBadgeText, tint = Color.White, modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                    Text(merchantBadgeText, fontSize = 12.sp, color = Success, fontWeight = FontWeight.SemiBold)
                    val savedBio = remember(user?.id) { prefs.getString("merchant_bio_${user?.id}", null) }
                    Text(
                        text = savedBio ?: "تاجر مغربي موثوق على منصة غسان ستور",
                        fontSize = 13.sp,
                        color = Color.White.copy(alpha = 0.75f),
                        lineHeight = 19.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )

                    Spacer(Modifier.height(14.dp))

                    // Actions: edit (gradient) + settings (ghost)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                                .shadow(8.dp, RoundedCornerShape(14.dp), spotColor = BrandLight.copy(alpha = 0.4f))
                                .clip(RoundedCornerShape(14.dp))
                                .background(Brush.horizontalGradient(listOf(Color(0xFFAB3CF7), Brand, Color(0xFF6366F1))))
                                .clickable { showEditSheet = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Default.Edit, null, tint = Color.White, modifier = Modifier.size(17.dp))
                                Text(if (lang == AppLanguage.ENGLISH) "Edit Profile" else "تعديل الحساب", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(LocalAppColors.current.surfaceVariant)
                                .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(14.dp))
                                .clickable { onNavigateToSettings() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Settings, null, tint = LocalAppColors.current.onBackground, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }

        // ── TABS ─────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(LocalAppColors.current.surfaceVariant)
                .padding(4.dp)
        ) {
            ProfileSegmentTab(icon = Icons.Default.GridOn, label = if (lang == AppLanguage.ENGLISH) "Shop" else "المنتجات", isSelected = selectedSubTab == 0, modifier = Modifier.weight(1f)) { selectedSubTab = 0 }
            ProfileSegmentTab(icon = Icons.Default.PlayArrow, label = if (lang == AppLanguage.ENGLISH) "Reels" else "الريلز", isSelected = selectedSubTab == 1, modifier = Modifier.weight(1f)) { selectedSubTab = 1 }
            ProfileSegmentTab(icon = Icons.Default.Storefront, label = if (lang == AppLanguage.ENGLISH) "Store" else "المتجر", isSelected = selectedSubTab == 2, modifier = Modifier.weight(1f)) { selectedSubTab = 2 }
        }

        // ── CONTENT ──────────────────────────────────────────
        Box(modifier = Modifier.weight(1f)) {
            AnimatedContent(
                targetState = selectedSubTab,
                transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(200)) },
                label = "profile_tab"
            ) { tab ->
                when (tab) {
                    0 -> {
                        if (activeProducts.isEmpty()) {
                            EmptyTabPlaceholder(text = if (lang == AppLanguage.ENGLISH) "No products yet" else "لا توجد منتجات بعد", icon = Icons.Default.Inventory2)
                        } else {
                            LazyVerticalGrid(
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
                            EmptyTabPlaceholder(text = if (lang == AppLanguage.ENGLISH) "No reels yet" else "لا توجد ريلز بعد", icon = Icons.Default.PlayCircle)
                        } else {
                            LazyVerticalGrid(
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
                                tint = Color(0xFF25D366)
                            )
                            val displayResponse = remember(user?.id) { prefs.getString("merchant_response_${user?.id}", null) ?: "يرد خلال ساعات" }
                            StoreInfoCard(
                                icon = Icons.Default.Schedule,
                                label = "أوقات الاستجابة",
                                value = displayResponse,
                                tint = Color(0xFF8B5CF6)
                            )
                            val displayPayment = remember(user?.id) { prefs.getString("merchant_payment_${user?.id}", null) ?: "الدفع عند الاستلام / تحويل بنكي" }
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
            currentBio = prefs.getString("merchant_bio_${user?.id}", null) ?: "تاجر مغربي موثوق على منصة غسان ستور",
            currentResponseTime = prefs.getString("merchant_response_${user?.id}", null) ?: "يرد خلال ساعات",
            currentPaymentMethod = prefs.getString("merchant_payment_${user?.id}", null) ?: "الدفع عند الاستلام / تحويل بنكي آمن",
            onDismiss = { showEditSheet = false },
            onSave = { name, phone, bio, response, payment ->
                profileViewModel.updateProfile(name, phone, user?.avatarUri ?: "", user?.coverUri ?: "")
                prefs.edit()
                    .putString("merchant_bio_${user?.id}", bio)
                    .putString("merchant_response_${user?.id}", response)
                    .putString("merchant_payment_${user?.id}", payment)
                    .apply()
                showEditSheet = false
                Toast.makeText(context, "✓ تم حفظ التغييرات", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

// ── Helpers (same logic, premium look) ─────────────────────

@Composable
private fun ProfileStatBig(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(value, fontWeight = FontWeight.Black, fontSize = 19.sp, color = Color.White)
        Text(label, fontSize = 11.sp, color = Color.White.copy(alpha = 0.65f))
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
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(11.dp))
            .background(if (isSelected) Brush.linearGradient(GradientBrand) else Brush.linearGradient(listOf(Color.Transparent, Color.Transparent)))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onClick() }
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, tint = if (isSelected) Color.White else LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(17.dp))
            Text(
                label,
                fontSize = 12.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                color = if (isSelected) Color.White else LocalAppColors.current.onSurfaceMuted
            )
        }
    }
}

@Composable
private fun EmptyTabPlaceholder(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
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
    }
}

@Composable
private fun StoreInfoCard(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String, tint: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(3.dp, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .background(LocalAppColors.current.surface)
            .border(1.dp, LocalAppColors.current.border.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 8.dp)
                .navigationBarsPadding()
                .imePadding(),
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

// ── Thumbnail Composables ─────────────────────────────────────

@Composable
private fun ProductProfileThumbnail(
    product: com.example.data.database.ProductEntity,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(14.dp))
            .background(LocalAppColors.current.surfaceVariant)
            .clickable { onClick() }
    ) {
        if (product.logoUri.isBlank() || product.logoUri == "placeholder" || product.logoUri == "logo_store" || product.logoUri == "default_logo") {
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
                model = ImageRequest.Builder(LocalContext.current).data(product.logoUri).crossfade(true).size(800, 800).build(),
                placeholder = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                error = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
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

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(14.dp))
            .background(LocalAppColors.current.surfaceVariant)
            .clickable { onClick() }
    ) {
        val thumbUrl = reel.thumbnailUri.takeIf { it.isNotBlank() } ?: reel.videoUri
        if (thumbUrl.isNotBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(thumbUrl).crossfade(true).size(800, 800).build(),
                placeholder = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                error = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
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

        IconButton(onClick = { onToggleLike(reel.id) }, modifier = Modifier.align(Alignment.TopEnd).size(32.dp)) {
            Icon(
                if (isLiked) Icons.Filled.Favorite else Icons.Default.FavoriteBorder,
                "Like", tint = if (isLiked) Color.Red else Color.White
            )
        }

        Box(
            modifier = Modifier.size(32.dp).align(Alignment.Center).background(Color.Black.copy(alpha = 0.4f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(17.dp))
        }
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
