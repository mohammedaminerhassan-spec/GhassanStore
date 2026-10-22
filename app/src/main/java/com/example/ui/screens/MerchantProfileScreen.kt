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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import androidx.compose.ui.res.painterResource
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ProductViewModel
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
    profileViewModel: ProfileViewModel,
    shopViewModel: com.example.ui.viewmodel.ShopViewModel,
    authViewModel: AuthViewModel,
    productViewModel: ProductViewModel,
    reelViewModel: ReelViewModel,
    onBack: () -> Unit = {},
    onNavigateToMessage: (String, String, String, String) -> Unit = { _, _, _, _ -> },
    onProductClick: (String) -> Unit = {},
    onReelClick: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val user by authViewModel.currentUser.collectAsStateWithLifecycle()
    val merchant by profileViewModel.visitingProfile.collectAsStateWithLifecycle()
    val isPremium by profileViewModel.isPremium.collectAsStateWithLifecycle()
    val subscriptionTier by profileViewModel.subscriptionTier.collectAsStateWithLifecycle()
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
    val cachedMerchantProducts by remember(merchantId) {
        shopViewModel.recentProductsForMerchant(merchantId, limit = 100)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val cachedMerchantReels by remember(merchantId) {
        shopViewModel.recentReelsForMerchant(merchantId, limit = 100)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeProducts = remember(visitingProductsState, cachedMerchantProducts) {
        (visitingProductsState + cachedMerchantProducts).filter { it.merchantId == merchantId }
            .distinctBy { it.id }.sortedByDescending { it.dateAdded }
    }
    val activeReels = remember(visitingReelsState, cachedMerchantReels) {
        (visitingReelsState + cachedMerchantReels).filter { it.merchantId == merchantId }
            .distinctBy { it.id }.sortedByDescending { it.dateAdded }
    }
    var selectedSubTab by remember { mutableIntStateOf(0) }
    val productGridState = rememberLazyGridState()
    val reelGridState = rememberLazyGridState()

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
    var showEditSheet by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("ghassanstore_settings", android.content.Context.MODE_PRIVATE) }
    val verifiedMerchantName = merchant?.name ?: "التاجر المغربي"
    val merchantBadgeText = "بائع معتمد"
    val merchantPhone = merchant?.phone ?: ""
    val phoneInfo = "واتساب: $merchantPhone"
    val averageRating = remember(activeProducts) {
        if (activeProducts.isEmpty()) 4.8
        else activeProducts.map { it.rating.toDouble() }.average().let { if (it.isNaN()) 4.8 else it }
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
                        model = ImageRequest.Builder(LocalContext.current).data(avatarUrl).crossfade(true).size(256, 256).build(),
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
                ProfileStat("0", if (lang == AppLanguage.ENGLISH) "Following" else "أتابع")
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
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .background(
                            when {
                                isPremium && subscriptionTier.isGold -> Brush.linearGradient(listOf(Color(0xFFF59E0B), Color(0xFFF97316)))
                                isPremium -> Brush.linearGradient(listOf(Color(0xFF7C3AED), Color(0xFF6366F1)))
                                else -> Brush.linearGradient(listOf(Color(0xFF3B82F6), Color(0xFF2563EB)))
                            },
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
            Text(merchantBadgeText, fontSize = 12.sp, color = Color(0xFF10B981))
            val displayBio = "تاجر مغربي موثوق على منصة غسان ستور"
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
            PrimaryButton(
                text = if (isFollowing) "متابَع ✓" else "متابعة",
                onClick = { shopViewModel.toggleFollow(merchantId) },
                modifier = Modifier.weight(1f).height(42.dp),
                icon = if (isFollowing) Icons.Default.Check else Icons.Default.PersonAdd
            )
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
                modifier = Modifier.weight(1f).height(42.dp),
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
                .height(46.dp)
        ) {
            ProfileTab(icon = Icons.Default.GridOn, isSelected = selectedSubTab == 0) { selectedSubTab = 0 }
            ProfileTab(icon = Icons.Default.PlayArrow, isSelected = selectedSubTab == 1) { selectedSubTab = 1 }
            ProfileTab(icon = Icons.Default.Storefront, isSelected = selectedSubTab == 2) { selectedSubTab = 2 }
        }
        Box(modifier = Modifier.weight(1f)) {
            when (selectedSubTab) {
                0 -> {
                    if (activeProducts.isEmpty()) {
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
                            state = reelGridState,
                            columns = GridCells.Fixed(3),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(activeReels, key = { it.id }) { reel ->
                                ReelProfileThumbnail(reel = reel) {
                                    onReelClick(reel.id)
                                }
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
                                val displayPhone = merchant?.phone ?: user?.phone ?: "غير محدد"
                                StoreInfoRow(Icons.Default.Phone, "رقم الهاتف (واتساب)", displayPhone, Color(0xFF25D366))
                                val displayResponse = remember(merchant?.id) { prefs.getString("store_response_${merchant?.id ?: user?.id}", null) ?: prefs.getString("merchant_response_${merchant?.id ?: user?.id}", null) ?: "يرد خلال ساعات" }
                                StoreInfoRow(Icons.Default.Schedule, "أوقات الاستجابة", displayResponse, Color(0xFF8B5CF6))
                                val displayPayment = remember(merchant?.id) { prefs.getString("store_payment_${merchant?.id ?: user?.id}", null) ?: prefs.getString("merchant_payment_${merchant?.id ?: user?.id}", null) ?: "الدفع عند الاستلام / تحويل بنكي" }
                                StoreInfoRow(Icons.Default.Payment, "طريقة الدفع", displayPayment, Color(0xFF10B981))
                                StoreInfoRow(Icons.Default.VerifiedUser, "حالة الحساب", merchantBadgeText, Color(0xFF3B82F6))
                            }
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
            currentBio = prefs.getString("store_bio_${merchant?.id ?: user?.id}", null) ?: prefs.getString("merchant_bio_${merchant?.id ?: user?.id}", null) ?: "تاجر مغربي موثوق على منصة غسان ستور",
            currentResponseTime = prefs.getString("store_response_${merchant?.id ?: user?.id}", null) ?: prefs.getString("merchant_response_${merchant?.id ?: user?.id}", null) ?: "يرد خلال ساعات",
            currentPaymentMethod = prefs.getString("store_payment_${merchant?.id ?: user?.id}", null) ?: prefs.getString("merchant_payment_${merchant?.id ?: user?.id}", null) ?: "الدفع عند الاستلام / تحويل بنكي آمن",
            onDismiss = { showEditSheet = false },
            onSave = { name, phone, bio, response, payment ->
                profileViewModel.updateProfile(name, phone, user?.avatarUri ?: "", user?.coverUri ?: "")
                prefs.edit()
                    .putString("store_bio_${merchant?.id ?: user?.id}", bio)
                    .putString("store_response_${merchant?.id ?: user?.id}", response)
                    .putString("store_payment_${merchant?.id ?: user?.id}", payment)
                    .apply()
                showEditSheet = false
                Toast.makeText(context, "✓ تم حفظ التغييرات", Toast.LENGTH_SHORT).show()
            }
        )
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
private fun RowScope.ProfileTab(icon: androidx.compose.ui.graphics.vector.ImageVector, isSelected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, tint = if (isSelected) BrandLight else LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(22.dp))
            if (isSelected) Box(modifier = Modifier.padding(top = 2.dp).width(32.dp).height(2.dp).background(BrandLight, RoundedCornerShape(1.dp)))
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
        Icon(icon, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(48.dp))
        Spacer(modifier = Modifier.height(12.dp))
        Text(text, color = LocalAppColors.current.onSurfaceMuted, fontSize = 14.sp)
    }
}
@Composable
private fun StoreInfoRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String, tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Column {
            Text(label, fontSize = 11.sp, color = LocalAppColors.current.onSurfaceMuted)
            Text(value, fontSize = 13.sp, color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Medium)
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
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                "تعديل الملف الشخصي",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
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
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) BrandLight.copy(alpha = 0.15f) else LocalAppColors.current.surfaceVariant)
                            .border(1.dp, if (selected) BrandLight.copy(alpha = 0.5f) else Color.Transparent, RoundedCornerShape(10.dp))
                            .clickable { paymentMethod = option }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(option, fontSize = 13.sp, color = if (selected) BrandLight else LocalAppColors.current.onBackground)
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
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) BrandLight.copy(alpha = 0.2f) else LocalAppColors.current.surfaceVariant)
                            .border(1.dp, if (selected) BrandLight else Color.Transparent, RoundedCornerShape(8.dp))
                            .clickable { responseTime = option }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(option, fontSize = 10.sp, color = if (selected) BrandLight else LocalAppColors.current.onSurfaceMuted, textAlign = TextAlign.Center)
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
    Box(
        modifier = Modifier
            .aspectRatio(1f)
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
                Text(product.title.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 24.sp)
            }
        } else {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(product.logoUri).crossfade(true).size(480, 480).build(),
                placeholder = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                error = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                contentDescription = product.title, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(4.dp)
                .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 2.dp)
        ) {
            Text("${product.price.toInt()} ${product.currency}", color = GoldLight, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
    }
}
@Composable
private fun ReelProfileThumbnail(
    reel: com.example.data.database.ReelEntity,
    onClick: () -> Unit
) {
    val reelViewModel: com.example.ui.viewmodel.ReelViewModel = hiltViewModel()
    val likedReelIds by reelViewModel.likedReelIds.collectAsStateWithLifecycle()
    val isLiked = reel.id in likedReelIds
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(LocalAppColors.current.surfaceVariant)
            .clickable { onClick() }
    ) {
        val thumbUrl = reel.thumbnailUri.takeIf { it.isNotBlank() } ?: reel.videoUri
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
        Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.5f)))))
        Column(modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(Icons.Default.Visibility, null, tint = Color.White, modifier = Modifier.size(11.dp))
                Text("${reel.viewsCount}", color = Color.White, fontSize = 10.sp)
            }
        }
        IconButton(onClick = { reelViewModel.toggleLike(reel.id, null) }, modifier = Modifier.align(Alignment.TopEnd).size(30.dp)) {
            Icon(
                if (isLiked) Icons.Filled.Favorite else Icons.Default.FavoriteBorder,
                "Like", tint = if (isLiked) Color.Red else Color.White
            )
        }
        Box(
            modifier = Modifier.size(30.dp).align(Alignment.Center).background(Color.Black.copy(alpha = 0.4f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(16.dp))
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
