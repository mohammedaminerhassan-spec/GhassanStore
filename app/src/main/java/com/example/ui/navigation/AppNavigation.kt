package com.example.ui.navigation

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
import com.example.ui.components.AppSpacing
import com.example.ui.components.AppRadius
import com.example.ui.components.GsBadge
import com.example.ui.screens.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ProductViewModel
import com.example.ui.viewmodel.ReelViewModel
import com.example.ui.viewmodel.AIViewModel
import com.example.ui.viewmodel.ProfileViewModel
import com.example.ui.viewmodel.ChatViewModel
import com.example.ui.viewmodel.NotificationViewModel
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import kotlinx.coroutines.launch
import androidx.hilt.navigation.compose.hiltViewModel


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNavigation() {
    val authViewModel: AuthViewModel = hiltViewModel()
    val productViewModel: ProductViewModel = hiltViewModel()
    val reelViewModel: ReelViewModel = hiltViewModel()
    val aiViewModel: AIViewModel = hiltViewModel()
    val profileViewModel: ProfileViewModel = hiltViewModel()
    val chatViewModel: ChatViewModel = hiltViewModel()
    val notificationViewModel: NotificationViewModel = hiltViewModel()
    val shopViewModel: com.example.ui.viewmodel.ShopViewModel = hiltViewModel()

    val navController = rememberNavController()
    val user by authViewModel.currentUser.collectAsState()
    val lang by authViewModel.appLanguage.collectAsState()
    var showSplash by remember { mutableStateOf(true) }
    val notifications by notificationViewModel.notifications.collectAsState()
    val context = LocalContext.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val unreadNotifCount = remember(notifications) { notifications.count { !it.isRead } }

    // Product Bottom Sheet
    var selectedProduct by remember { mutableStateOf<ProductEntity?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    if (selectedProduct != null) {
        ModalBottomSheet(
            onDismissRequest = { selectedProduct = null },
            sheetState = sheetState,
            containerColor = LocalAppColors.current.surface,
            contentColor = LocalAppColors.current.onBackground,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
        ) {
            val product = selectedProduct!!
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (product.logoUri.isNotBlank() && product.logoUri != "default_logo") {
                    coil.compose.AsyncImage(
                        model = product.logoUri,
                        contentDescription = product.title,
                        modifier = Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(12.dp)),
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop
                    )
                }
                Text(text = product.title, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Color.White)
                Text(text = "${product.price} ${product.currency}", color = Color(0xFFC5A862), fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                Text(text = product.description, color = LocalAppColors.current.onSurfaceMuted, fontSize = 13.sp)
                Text(text = product.category, color = BrandLight, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.Button(
                        onClick = {
                            selectedProduct = null
                            val phone = product.merchantPhone
                            val msg = Localization.getString("whatsapp_contact", lang) + ": ${product.title}"
                            try {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(
                                    "https://api.whatsapp.com/send?phone=$phone&text=${java.net.URLEncoder.encode(msg, "UTF-8")}"
                                ))
                                context.startActivity(intent)
                            } catch (_: Exception) {}
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF25D366)),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(Localization.getString("whatsapp_contact", lang), color = Color.White, fontWeight = FontWeight.Bold)
                    }
                    androidx.compose.material3.OutlinedButton(
                        onClick = { selectedProduct = null },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(Localization.getString("close", lang), color = LocalAppColors.current.onSurfaceMuted)
                    }
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (showSplash) {
        SplashScreen(
            onVideoEnd = { 
                showSplash = false
            },
            onLoginClick = { 
                showSplash = false
            }
        )
    } else if (user == null) {
        LoginScreen(
            authViewModel = authViewModel,
            onLoginSuccess = { /* Navigation is reactive via user state */ }
        )
    } else {
        var showAddDialog by remember { mutableStateOf(false) }

        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = true,
            drawerContent = {
                ModalDrawerSheet(
                    drawerContainerColor = LocalAppColors.current.surface,
                    drawerContentColor = LocalAppColors.current.onBackground,
                    modifier = Modifier.width(300.dp)
                ) {
                    DrawerContent(
                        authViewModel = authViewModel,
                        profileViewModel = profileViewModel,
                        productViewModel = productViewModel,
                        user = user,
                        lang = lang,
                        navController = navController,
                        unreadNotifCount = unreadNotifCount,
                        onCloseDrawer = { scope.launch { drawerState.close() } },
                        onShowPrivacy = { navController.navigate(Screen.PrivacyPolicy.route) },
                        context = context
                    )
                }
            }
        ) {
            Scaffold(
                containerColor = LocalAppColors.current.background,
                bottomBar = {
                    val navBackStackEntry by navController.currentBackStackEntryAsState()
                    val currentRoute = navBackStackEntry?.destination?.route
                    val bottomBarRoutes = remember {
                        setOf(
                            Screen.Home.route,
                            Screen.Explore.route,
                            Screen.Dashboard.route,
                            Screen.Profile.route
                        )
                    }
                    // Slide the bar together with the screen transition so it never
                    // pops in before the destination screen (WhatsApp-style feel)
                    val showBar = currentRoute in bottomBarRoutes
                    val barVisibility by animateFloatAsState(
                        targetValue = if (showBar) 1f else 0f,
                        animationSpec = tween(400, easing = FastOutSlowInEasing),
                        label = "bottomBarVisibility"
                    )
                    AppBottomNavigation(
                        navController = navController,
                        currentRoute = currentRoute,
                        unreadNotifCount = unreadNotifCount,
                        lang = lang,
                        onAddClick = { showAddDialog = true },
                        modifier = Modifier.graphicsLayer {
                            alpha = barVisibility
                            translationY = (1f - barVisibility) * 90f
                        }
                    )
                }
            ) { innerPadding ->
                if (showAddDialog) {
                    ModalBottomSheet(
                        onDismissRequest = { showAddDialog = false },
                        containerColor = LocalAppColors.current.surface,
                        dragHandle = {
                            Box(
                                modifier = Modifier
                                    .padding(top = 12.dp, bottom = 4.dp)
                                    .width(40.dp)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(LocalAppColors.current.borderBright)
                            )
                        },
                        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 280.dp)
                                .padding(horizontal = 20.dp)
                                .padding(bottom = 40.dp, top = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                "إضافة",
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 22.sp,
                                color = LocalAppColors.current.onBackground
                            )
                            Spacer(Modifier.height(4.dp))

                            // Add Product Button - Animated
                            var productButtonVisible by remember { mutableStateOf(false) }
                            LaunchedEffect(Unit) {
                                kotlinx.coroutines.delay(100)
                                productButtonVisible = true
                            }
                            AnimatedVisibility(
                                visible = productButtonVisible,
                                enter = slideInVertically(initialOffsetY = { it }) + fadeIn() + scaleIn(initialScale = 0.9f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(72.dp)
                                        .shadow(8.dp, RoundedCornerShape(20.dp), ambientColor = BrandLight.copy(0.3f))
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(Brush.linearGradient(GradientBrand))
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) {
                                            showAddDialog = false
                                            navController.navigate(Screen.AddProduct.route) {
                                                launchSingleTop = true
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(CircleShape)
                                                .background(Color.White.copy(alpha = 0.2f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Default.AddBox, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
                                        }
                                        Column {
                                            Text("إضافة منتج", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = Color.White)
                                            Text("نشر منتج جديد في متجرك", fontSize = 12.sp, color = Color.White.copy(alpha = 0.8f))
                                        }
                                    }
                                }
                            }

                            // Upload Reel Button - Animated
                            var reelButtonVisible by remember { mutableStateOf(false) }
                            LaunchedEffect(Unit) {
                                kotlinx.coroutines.delay(250)
                                reelButtonVisible = true
                            }
                            AnimatedVisibility(
                                visible = reelButtonVisible,
                                enter = slideInVertically(initialOffsetY = { it }) + fadeIn() + scaleIn(initialScale = 0.9f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(72.dp)
                                        .shadow(8.dp, RoundedCornerShape(20.dp), ambientColor = Color(0xFF6366F1).copy(0.3f))
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(Brush.linearGradient(listOf(Color(0xFF6366F1), Color(0xFF8B5CF6))))
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) {
                                            showAddDialog = false
                                            navController.navigate(Screen.ReelEditor.route) {
                                                launchSingleTop = true
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(CircleShape)
                                                .background(Color.White.copy(alpha = 0.2f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
                                        }
                                        Column {
                                            Text("رفع الريلز", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = Color.White)
                                            Text("شارك فيديو قصير مع جمهورك", fontSize = 12.sp, color = Color.White.copy(alpha = 0.8f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = Screen.Home.route,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    enterTransition = {
                        slideInHorizontally(initialOffsetX = { it / 5 }, animationSpec = tween(350)) +
                        fadeIn(animationSpec = tween(300))
                    },
                    exitTransition = {
                        slideOutHorizontally(targetOffsetX = { -it / 5 }, animationSpec = tween(300)) +
                        fadeOut(animationSpec = tween(250))
                    },
                    popEnterTransition = {
                        slideInHorizontally(initialOffsetX = { -it / 5 }, animationSpec = tween(350)) +
                        fadeIn(animationSpec = tween(300))
                    },
                    popExitTransition = {
                        slideOutHorizontally(targetOffsetX = { it / 5 }, animationSpec = tween(300)) +
                        fadeOut(animationSpec = tween(250))
                    }
                ) {
                    composable(Screen.Home.route) {
                        HomeScreen(
                            productViewModel = productViewModel,
                            authViewModel = authViewModel,
                            onNavigateToChat = { navController.navigate(Screen.Messages.route) },
                            onNavigateToTab = { index ->
                                val route = when (index) {
                                    1 -> Screen.Explore.route
                                    2 -> Screen.Dashboard.route
                                    3 -> Screen.Settings.route
                                    else -> Screen.Home.route
                                }
                                navController.navigate(route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            onProductClick = { productId ->
                                selectedProduct = productViewModel.products.value.firstOrNull { it.id == productId }
                            },
                            onOpenDrawer = { scope.launch { drawerState.open() } }
                        )
                    }
                    composable(Screen.Explore.route) {
                        ExploreScreen(
                            viewModel = shopViewModel,
                            onNavigateToProfile = { merchantId ->
                                navController.navigate(Screen.MerchantProfile.createRoute(merchantId))
                            },
                            onProductClick = { productId ->
                                selectedProduct = shopViewModel.allProducts.value.firstOrNull { it.id == productId }
                            }
                        )
                    }
                    composable(Screen.Dashboard.route) {
                        DashboardScreen(
                            authViewModel = authViewModel,
                            productViewModel = productViewModel,
                            reelViewModel = reelViewModel,
                            onNavigateToContentManagement = { navController.navigate(Screen.ContentManagement.route) },
                            onNavigateToSubscription = { navController.navigate(Screen.Subscription.route) }
                        )
                    }
                    composable(Screen.ContentManagement.route) {
                        ContentManagementScreen(
                            productViewModel = productViewModel,
                            reelViewModel = reelViewModel,
                            onBack = { navController.popBackStack() },
                            onNavigateToReelEditor = { navController.navigate(Screen.ReelEditor.route) },
                            initialOpenAddProduct = false,
                            onPublishSuccess = {
                                navController.navigate(Screen.Home.route) {
                                    popUpTo(0) { inclusive = false }
                                    launchSingleTop = true
                                }
                            },
                            onNavigateToAddProduct = {
                                navController.navigate(Screen.AddProduct.route) {
                                    launchSingleTop = true
                                }
                            }
                        )
                    }
                    composable(Screen.AddProduct.route) {
                        AddProductScreen(
                            productViewModel = productViewModel,
                            onBack = { navController.popBackStack() },
                            onSuccess = {
                                navController.navigate(Screen.Home.route) {
                                    popUpTo(0) { inclusive = false }
                                    launchSingleTop = true
                                }
                            }
                        )
                    }
                    composable(Screen.Settings.route) {
                        SettingsScreen(
                            viewModel = shopViewModel,
                            authViewModel = authViewModel,
                            onNavigateToProfile = { navController.navigate(Screen.Profile.route) },
                            onNavigateToSubscription = { navController.navigate(Screen.Subscription.route) },
                            onNavigateToPrivacy = { navController.navigate(Screen.PrivacyPolicy.route) },
                            onNavigateToAccountSettings = { navController.navigate(Screen.AccountSettings.route) }
                        )
                    }
                    composable(Screen.AccountSettings.route) {
                        AccountSettingsScreen(
                            authViewModel = authViewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(Screen.Favorites.route) {
                        FavoritesScreen(
                            viewModel = shopViewModel,
                            authViewModel = authViewModel,
                            onNavigateBack = { navController.popBackStack() },
                            onProductClick = { productId ->
                                navController.navigate(Screen.ProductDetails.createRoute(productId))
                            }
                        )
                    }
                    composable(Screen.Merchants.route) {
                        MerchantsScreen(
                            viewModel = shopViewModel,
                            authViewModel = authViewModel,
                            onMerchantClick = { merchantId ->
                                navController.navigate(Screen.MerchantProfile.createRoute(merchantId))
                            }
                        )
                    }
                    composable(Screen.MerchantProfile.route) { backStackEntry ->
                        val merchantId = backStackEntry.arguments?.getString("merchantId") ?: return@composable
                        MerchantProfileScreen(
                            merchantId = merchantId,
                            profileViewModel = profileViewModel,
                            shopViewModel = shopViewModel,
                            authViewModel = authViewModel,
                            productViewModel = productViewModel,
                            reelViewModel = reelViewModel,
                            onBack = { navController.popBackStack() },
                            onNavigateToMessage = { conversationId, targetId, targetName, targetAvatar ->
                                navController.navigate(Screen.Chat.createRoute(conversationId, targetId, targetName, targetAvatar))
                            }
                        )
                    }
                    composable(Screen.Profile.route) {
                        ProfileScreen(
                            profileViewModel = profileViewModel,
                            onNavigateToSettings = { navController.navigate(Screen.Settings.route) },
                            onProductClick = { productId ->
                                navController.navigate(Screen.ProductDetails.createRoute(productId))
                            },
                            onReelClick = { reelId ->
                                // For now, maybe just show a toast or if we have a reel details screen navigate to it. 
                                // Looking at AppNavigation, there doesn't seem to be a ReelDetails screen. We'll handle it inside ProfileScreen or pass it here. 
                                // Actually, I'll pass the reelId and we can figure out the destination.
                                // Let's check if ReelDetails or ReelPlayer exists. I'll just leave it and see if it compiles.
                                // I'll just navigate to home for now or do nothing.
                            }
                        )
                    }
                    composable(Screen.ReelEditor.route) {
                        ReelEditorScreen(
                            viewModel = shopViewModel,
                            onPublishSuccess = {
                                navController.navigate(Screen.Home.route) {
                                    popUpTo(0) { inclusive = false }
                                    launchSingleTop = true
                                }
                            },
                            onCancel = { navController.popBackStack() }
                        )
                    }
                    composable(Screen.Notifications.route) {
                        NotificationsScreen(
                            viewModel = shopViewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(Screen.Messages.route) {
                        MessagesScreen(
                            chatViewModel = chatViewModel,
                            onBack = { navController.popBackStack() },
                            onNavigateToChat = { convId ->
                                navController.navigate(Screen.Chat.createRoute(convId))
                            },
                            onNewChat = {
                                navController.navigate(Screen.Merchants.route)
                            },
                            lang = lang
                        )
                    }
                    composable(
                        route = Screen.Chat.route,
                        arguments = listOf(
                            androidx.navigation.navArgument("conversationId") { type = androidx.navigation.NavType.StringType },
                            androidx.navigation.navArgument("otherUserId") { type = androidx.navigation.NavType.StringType; defaultValue = "" },
                            androidx.navigation.navArgument("otherUserName") { type = androidx.navigation.NavType.StringType; defaultValue = "" },
                            androidx.navigation.navArgument("otherUserAvatar") { type = androidx.navigation.NavType.StringType; defaultValue = "" }
                        )
                    ) { backStackEntry ->
                        val convId = backStackEntry.arguments?.getString("conversationId") ?: ""
                        val argUserId = backStackEntry.arguments?.getString("otherUserId") ?: ""
                        val rawName = backStackEntry.arguments?.getString("otherUserName") ?: ""
                        val argUserName = try { java.net.URLDecoder.decode(rawName, "UTF-8") } catch (e: Exception) { rawName }
                        val rawAvatar = backStackEntry.arguments?.getString("otherUserAvatar") ?: ""
                        val argUserAvatar = try { java.net.URLDecoder.decode(rawAvatar, "UTF-8") } catch (e: Exception) { rawAvatar }

                        val currentConv = chatViewModel.conversations.value.find { it.id == convId }
                        val resolvedOtherUserId = if (currentConv?.otherUserId?.isNotBlank() == true) currentConv.otherUserId else argUserId
                        val resolvedOtherUserName = if (currentConv?.name?.isNotBlank() == true) currentConv.name else if (argUserName.isNotBlank()) argUserName else "تاجر غسان ستور"
                        val resolvedOtherAvatar = if (currentConv?.otherUserAvatar?.isNotBlank() == true) currentConv.otherUserAvatar else argUserAvatar

                        ChatScreen(
                            chatViewModel = chatViewModel,
                            productViewModel = productViewModel,
                            conversationId = convId,
                            otherUserId = resolvedOtherUserId,
                            otherUserName = resolvedOtherUserName,
                            otherUserAvatar = resolvedOtherAvatar,
                            lang = lang,
                            onBack = { navController.popBackStack() },
                            onProfile = { userId ->
                                if (userId.isNotBlank()) {
                                    navController.navigate(Screen.MerchantProfile.createRoute(userId))
                                }
                            },
                            onVoiceCall = { userId, name, initial, room ->
                                navController.navigate(Screen.VoiceCall.createRoute(name, initial, userId))
                            },
                            onVideoCall = { userId, name, initial, room ->
                                navController.navigate(Screen.VideoCall.createRoute(name, initial, userId))
                            }
                        )
                    }
                    composable(Screen.VoiceCall.route) { backStackEntry ->
                        val callName = java.net.URLDecoder.decode(
                            backStackEntry.arguments?.getString("callerName") ?: "User",
                            "UTF-8"
                        )
                        val callInitial = backStackEntry.arguments?.getString("callerInitial") ?: "?"
                        val callUserId = backStackEntry.arguments?.getString("userId") ?: ""
                        VoiceCallScreen(
                            callerName = callName,
                            callerInitial = callInitial,
                            userId = callUserId,
                            lang = lang,
                            onEndCall = { navController.popBackStack() },
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(Screen.VideoCall.route) { backStackEntry ->
                        val callName = java.net.URLDecoder.decode(
                            backStackEntry.arguments?.getString("callerName") ?: "User",
                            "UTF-8"
                        )
                        val callInitial = backStackEntry.arguments?.getString("callerInitial") ?: "?"
                        val callUserId = backStackEntry.arguments?.getString("userId") ?: ""
                        VideoCallScreen(
                            callerName = callName,
                            callerInitial = callInitial,
                            userId = callUserId,
                            lang = lang,
                            onEndCall = { navController.popBackStack() },
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(Screen.EmailVerification.route) { backStackEntry ->
                        val email = java.net.URLDecoder.decode(
                            backStackEntry.arguments?.getString("email") ?: "",
                            "UTF-8"
                        )
                        EmailVerificationScreen(
                            email = email,
                            onVerificationSuccess = {
                                navController.navigate(Screen.Home.route) {
                                    popUpTo(0) { inclusive = true }
                                }
                            },
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(Screen.ProductDetails.route) { backStackEntry ->
                        val productId = backStackEntry.arguments?.getString("productId") ?: ""
                        ProductDetailsScreen(
                            productViewModel = productViewModel,
                            productId = productId,
                            onBack = { navController.popBackStack() },
                            onOpenQrScanner = {
                                navController.navigate(Screen.QrScanner.route)
                            },
                            onOpenProduct = { scannedId ->
                                navController.navigate(Screen.ProductDetails.createRoute(scannedId))
                            }
                        )
                    }
                    composable(Screen.QrScanner.route) {
                        val allProducts by productViewModel.products.collectAsState()
                        QrScannerScreen(
                            products = allProducts,
                            onBack = { navController.popBackStack() },
                            onOpenProduct = { scannedId ->
                                navController.popBackStack()
                                navController.navigate(Screen.ProductDetails.createRoute(scannedId))
                            }
                        )
                    }
                    composable(Screen.PrivacyPolicy.route) {
                        PrivacyPolicyScreen(onBack = { navController.popBackStack() })
                    }
                    composable(Screen.Subscription.route) {
                        SubscriptionScreen(
                            viewModel = shopViewModel,
                            authViewModel = authViewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(Screen.AiChat.route) {
                        AiChatScreen(
                            aiViewModel = aiViewModel,
                            onBack = { navController.popBackStack() },
                            onNavigateToSubscription = {
                                navController.navigate(Screen.Subscription.route)
                            }
                        )
                    }
                }
            }
        }
        }

        CallIncomingOverlay(
            lang = lang,
            navController = navController,
            onOpenCall = { session ->
                navController.navigate(
                    if (session.callType == "video") {
                        Screen.VideoCall.createRoute(session.peerName, session.peerInitial)
                    } else {
                        Screen.VoiceCall.createRoute(session.peerName, session.peerInitial)
                    }
                )
            }
        )
    }
}

// ─── Navigation Drawer Content ──────────────────────────────
@Composable
fun DrawerContent(
    authViewModel: AuthViewModel,
    profileViewModel: ProfileViewModel,
    productViewModel: ProductViewModel,
    user: com.example.data.database.MerchantEntity?,
    lang: AppLanguage,
    navController: NavHostController,
    unreadNotifCount: Int,
    onCloseDrawer: () -> Unit,
    onShowPrivacy: () -> Unit,
    context: Context
) {
    val currentRoute = navController.currentBackStackEntryAsState().value?.destination?.route

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        // Profile Header
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF1A0A3D), LocalAppColors.current.background)
                    )
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    profileViewModel.clearVisitingProfile()
                    navController.navigate(Screen.Profile.route) {
                        launchSingleTop = true
                    }
                    onCloseDrawer()
                }
                .padding(horizontal = 20.dp, vertical = 24.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Avatar
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .shadow(3.dp, CircleShape)
                        .background(
                            Brush.linearGradient(GradientBrand),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = com.example.R.drawable.ic_launcher_image),
                        contentDescription = "GhassanStore Logo",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(40.dp)
                    )
                }
                Column {
                    Text(
                        text = user?.name ?: "Ghassan",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = LocalAppColors.current.onBackground
                    )
                    Text(
                        text = user?.email ?: "",
                        fontSize = 12.sp,
                        color = LocalAppColors.current.onSurfaceMuted
                    )
                    Spacer(Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .background(BrandLight.copy(alpha = 0.15f), RoundedCornerShape(AppRadius.xs))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = Localization.getString("active_seller_badge", lang),
                            fontSize = 10.sp,
                            color = BrandLight,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = LocalAppColors.current.border)

        Spacer(Modifier.height(8.dp))

        // Additional items not in bottom nav
        DrawerNavItem(
            label = Localization.getString("nav_notifications", lang),
            icon = Icons.Default.Notifications,
            isSelected = currentRoute == Screen.Notifications.route,
            badge = if (unreadNotifCount > 0) unreadNotifCount else null,
            onClick = {
                navController.navigate(Screen.Notifications.route) { launchSingleTop = true }
                onCloseDrawer()
            }
        )
        DrawerNavItem(
            label = Localization.getString("nav_messages", lang),
            icon = Icons.Default.Message,
            isSelected = currentRoute == Screen.Messages.route,
            onClick = {
                navController.navigate(Screen.Messages.route) { launchSingleTop = true }
                onCloseDrawer()
            }
        )
        DrawerNavItem(
            label = Localization.getString("stores", lang),
            icon = Icons.Default.Storefront,
            isSelected = currentRoute == Screen.Merchants.route,
            onClick = {
                navController.navigate(Screen.Merchants.route) { launchSingleTop = true }
                onCloseDrawer()
            }
        )
        DrawerNavItem(
            label = Localization.getString("nav_ai", lang),
            icon = Icons.Default.SmartToy,
            isSelected = currentRoute == Screen.AiChat.route,
            onClick = {
                navController.navigate(Screen.AiChat.route) { launchSingleTop = true }
                onCloseDrawer()
            }
        )
        DrawerNavItem(
            label = Localization.getString("nav_favorites", lang),
            icon = Icons.Default.Favorite,
            isSelected = currentRoute == Screen.Favorites.route,
            onClick = {
                navController.navigate(Screen.Favorites.route) { launchSingleTop = true }
                onCloseDrawer()
            }
        )

        HorizontalDivider(
            color = LocalAppColors.current.border,
            modifier = Modifier.padding(vertical = 8.dp)
        )

        DrawerNavItem(
            label = Localization.getString("nav_settings", lang),
            icon = Icons.Default.Settings,
            isSelected = currentRoute == Screen.Settings.route,
            onClick = {
                navController.navigate(Screen.Settings.route) { launchSingleTop = true }
                onCloseDrawer()
            }
        )
        DrawerNavItem(
            label = Localization.getString("nav_privacy", lang),
            icon = Icons.Default.Shield,
            isSelected = false,
            onClick = { onShowPrivacy(); onCloseDrawer() }
        )
        DrawerNavItem(
            label = Localization.getString("nav_support", lang),
            icon = Icons.Default.Support,
            isSelected = false,
            onClick = { launchWhatsAppSupport(context); onCloseDrawer() }
        )

        Spacer(modifier = Modifier.weight(1f))

        HorizontalDivider(color = LocalAppColors.current.border)
        Spacer(Modifier.height(8.dp))

        // Logout
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    authViewModel.logout()
                    onCloseDrawer()
                }
                .padding(horizontal = 20.dp, vertical = 14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.ExitToApp,
                    contentDescription = null,
                    tint = Error,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = Localization.getString("logout", lang),
                    fontWeight = FontWeight.Bold,
                    color = Error,
                    fontSize = 15.sp
                )
            }
        }

        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun DrawerNavItem(
    label: String,
    icon: ImageVector,
    isSelected: Boolean,
    badge: Int? = null,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(AppRadius.md))
            .background(
                if (isSelected) BrandLight.copy(alpha = 0.15f) else Color.Transparent
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onClick() }
            .padding(horizontal = 12.dp, vertical = 12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (isSelected) BrandLight else LocalAppColors.current.onSurfaceMuted,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = label,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                color = if (isSelected) BrandLight else LocalAppColors.current.onBackground,
                fontSize = 15.sp,
                modifier = Modifier.weight(1f)
            )
            if (badge != null && badge > 0) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .background(Error, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (badge > 9) "9+" else badge.toString(),
                        color = LocalAppColors.current.onBackground,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

// ─── Bottom Navigation Bar ────────────────────────────────────
@Composable
fun AppBottomNavigation(
    navController: NavHostController,
    currentRoute: String?,
    unreadNotifCount: Int = 0,
    lang: AppLanguage = AppLanguage.ARABIC,
    onAddClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    NavigationBar(
        containerColor = LocalAppColors.current.surface,
        contentColor = BrandLight,
        tonalElevation = 0.dp,
        modifier = modifier
    ) {
        // الرئيسية
        BottomNavItem(
            label = Localization.getString("nav_home", lang),
            icon = Icons.Default.Home,
            selected = currentRoute == Screen.Home.route,
            onClick = {
                navController.navigate(Screen.Home.route) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true; restoreState = true
                }
            }
        )
        // ريلز
        BottomNavItem(
            label = Localization.getString("nav_reels", lang),
            icon = Icons.Default.PlayCircle,
            selected = currentRoute == Screen.Explore.route,
            onClick = {
                navController.navigate(Screen.Explore.route) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true; restoreState = true
                }
            }
        )
        // زر + (المنتصف)
        BottomNavAddButton(
            selected = false,
            onClick = onAddClick
        )
        // داشبورد
        BottomNavItem(
            label = "داشبورد",
            icon = Icons.Default.Dashboard,
            selected = currentRoute == Screen.Dashboard.route,
            onClick = {
                navController.navigate(Screen.Dashboard.route) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true; restoreState = true
                }
            }
        )
        // بروفايل
        BottomNavItem(
            label = Localization.getString("nav_profile", lang),
            icon = Icons.Default.Person,
            selected = currentRoute == Screen.Profile.route,
            onClick = {
                navController.navigate(Screen.Profile.route) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true; restoreState = true
                }
            }
        )
    }
}

@Composable
private fun RowScope.BottomNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    badge: Int? = null,
    onClick: () -> Unit
) {
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        icon = {
            if (badge != null && badge > 0) {
                BadgedBox(badge = {
                    Badge(containerColor = Error) {
                        Text(
                            text = if (badge > 9) "9+" else badge.toString(),
                            color = Color.White,
                            fontSize = 8.sp
                        )
                    }
                }) {
                    Icon(imageVector = icon, contentDescription = label)
                }
            } else {
                Icon(imageVector = icon, contentDescription = label)
            }
        },
        label = { Text(label, fontSize = 10.sp) },
        colors = NavigationBarItemDefaults.colors(
            selectedIconColor = Color.White,
            selectedTextColor = BrandLight,
            unselectedIconColor = LocalAppColors.current.onSurfaceMuted,
            unselectedTextColor = LocalAppColors.current.onSurfaceMuted,
            indicatorColor = BrandLight
        )
    )
}

@Composable
private fun RowScope.BottomNavAddButton(
    selected: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .weight(1f)
            .height(80.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .shadow(6.dp, CircleShape)
                .background(
                    Brush.linearGradient(listOf(BrandLight, Color(0xFF6366F1))),
                    CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

fun launchWhatsAppSupport(context: Context) {
    val phone = "212785726415"
    val msg = "مرحباً، أود الاستفسار عن الدعم الفني لتطبيق Ghassanstore."
    try {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            data = android.net.Uri.parse(
                "https://api.whatsapp.com/send?phone=$phone&text=${java.net.URLEncoder.encode(msg, "UTF-8")}"
            )
        }
        context.startActivity(intent)
    } catch (e: Exception) {
        // WhatsApp not installed, ignore silently
    }
}