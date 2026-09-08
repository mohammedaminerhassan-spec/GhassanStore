package com.example.ui.navigation

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import com.example.ui.navigation.components.DrawerContent
import com.example.ui.navigation.components.AddProductBottomSheet
import kotlinx.coroutines.launch
import androidx.hilt.navigation.compose.hiltViewModel


import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    val user by authViewModel.currentUser.collectAsStateWithLifecycle()
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    var showSplash by remember { mutableStateOf(true) }
    val notifications by notificationViewModel.notifications.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val unreadNotifCount = remember(notifications) { notifications.count { !it.isRead } }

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
    } else {
        var showAddDialog by remember { mutableStateOf(false) }

        // Drawer rule: ghir f Home screen + logged-in. Login/Privacy/wlad drawer
        // + reels/stats/profile mayt7elch fihom la b swipe la b button (button
        // kayn ghir f HomeAppBar). Hadi kat7eyed bug "drawer kayban f login".
        val drawerBackStackEntry by navController.currentBackStackEntryAsState()
        val drawerRoute = drawerBackStackEntry?.destination?.route
        val drawerEnabled = user != null && drawerRoute == Screen.Home.route

        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = drawerEnabled,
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
                        onLoginClick = { navController.navigate(Screen.Login.route) { launchSingleTop = true } },
                        context = context
                    )
                }
            }
        ) {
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
            val showBar = currentRoute in bottomBarRoutes

            Scaffold(
                containerColor = LocalAppColors.current.background,
                bottomBar = {
                    if (showBar) {
                        AppBottomNavigation(
                            navController = navController,
                            currentRoute = currentRoute,
                            unreadNotifCount = unreadNotifCount,
                            lang = lang,
                            onAddClick = { showAddDialog = true }
                        )
                    }
                }
            ) { innerPadding ->
                if (showAddDialog) {
                    AddProductBottomSheet(navController = navController, onDismiss = { showAddDialog = false })
                }

                // ── AUTH GATE v2 — single source of truth, kol screen msta9la ──
                // startDestination FIXED at first composition (session restored synchronously
                // in ShopRepository.init, so first `user` value is authoritative).
                // Recomputing it on every user change does NOT recreate NavHost —
                // old code left stale backstack + flicker. All transitions go via effects below.
                val startDestination = remember { if (user == null) Screen.Login.route else Screen.Home.route }
                // Public routes (guest allowed): Login + Privacy + EmailVerification.
                // Kolchi lokher requires auth — Home/Explore/Settings/Orders/... included.
                // Hadi kat7el mochkil "logout kayb9a f Home/Settings" dyal guard l9dim li kan
                // kay7mi ghir 12 route w kaynsa Home/Explore/Settings/Orders/ProductDetails.
                fun isPublicRoute(route: String?): Boolean {
                    if (route == null) return true
                    if (route == Screen.Login.route) return true
                    if (route.startsWith("privacy_policy")) return true
                    if (route.startsWith("email_verification")) return true
                    return false
                }
                // 1) Central logout gate: user -> null => clear ENTIRE backstack to Login.
                // popUpTo(0){inclusive=true} katms7 kolchi (Home/Dashboard/...), back button
                // mayrja3ch l screens dyal l-account l9dim. + clearResults bach Login
                // mayt-triggerach onLoginSuccess mn stale SUCCESS.
                LaunchedEffect(user) {
                    if (user == null) {
                        authViewModel.clearResults()
                        val cur = navController.currentBackStackEntry?.destination?.route
                        if (cur != null && !isPublicRoute(cur)) {
                            try {
                                navController.navigate(Screen.Login.route) {
                                    popUpTo(0) { inclusive = true }
                                    launchSingleTop = true
                                }
                            } catch (_: Exception) {}
                        }
                    }
                }
                // 2) Route guard: covers deep-links + race where currentRoute changes while logged out,
                // + prevents logged-in user from returning to Login via back button.
                LaunchedEffect(currentRoute, user) {
                    try {
                        if (user == null && currentRoute != null && !isPublicRoute(currentRoute)) {
                            if (currentRoute != Screen.Login.route) {
                                navController.navigate(Screen.Login.route) {
                                    popUpTo(0) { inclusive = true }
                                    launchSingleTop = true
                                }
                            }
                        } else if (user != null && currentRoute == Screen.Login.route) {
                            navController.navigate(Screen.Home.route) {
                                popUpTo(Screen.Login.route) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    } catch (_: Exception) {}
                }
                // 3) FCM deep-link consumer: follow->MerchantProfile, reel->ReelView,
                // product->ProductDetails, chat/message->Chat. Single-shot via consume().
                // Ila logged-out, auth gate lfou9 ghadi yrdo l Login (deep-link ytdrop).
                val deepLink by com.example.data.push.DeepLinkManager.pending.collectAsStateWithLifecycle()
                LaunchedEffect(deepLink) {
                    val target = deepLink ?: return@LaunchedEffect
                    val currentUser = user
                    if (currentUser == null) {
                        com.example.data.push.DeepLinkManager.consume()
                        return@LaunchedEffect
                    }
                    try {
                        when (target) {
                            is com.example.data.push.DeepLinkManager.Target.Follow -> {
                                val uid = target.userId
                                if (uid == currentUser.id) navController.navigate(Screen.Profile.route) { launchSingleTop = true }
                                else navController.navigate(Screen.MerchantProfile.createRoute(uid)) { launchSingleTop = true }
                            }
                            is com.example.data.push.DeepLinkManager.Target.Reel ->
                                navController.navigate(Screen.ReelView.createRoute(target.reelId)) { launchSingleTop = true }
                            is com.example.data.push.DeepLinkManager.Target.Product ->
                                navController.navigate(Screen.ProductDetails.createRoute(target.productId)) { launchSingleTop = true }
                            is com.example.data.push.DeepLinkManager.Target.Chat ->
                                navController.navigate(Screen.Chat.createRoute(target.conversationId)) { launchSingleTop = true }
                        }
                    } catch (_: Exception) {}
                    com.example.data.push.DeepLinkManager.consume()
                }
                NavHost(
                    navController = navController,
                    startDestination = startDestination,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            top = innerPadding.calculateTopPadding(),
                            bottom = if (showBar) innerPadding.calculateBottomPadding() else 0.dp
                        ),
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
                                navController.navigate(Screen.ProductDetails.createRoute(productId))
                            },
                            onOpenDrawer = { scope.launch { drawerState.open() } },
                            onOpenQrScanner = {
                                navController.navigate(Screen.QrScanner.route) { launchSingleTop = true }
                            },
                            onOrdersClick = {
                                navController.navigate(Screen.Orders.route) { launchSingleTop = true }
                            }
                        )
                    }
                    composable(Screen.Login.route) {
                        LoginScreen(
                            authViewModel = authViewModel,
                            onLoginSuccess = {
                                navController.navigate(Screen.Home.route) {
                                    popUpTo(Screen.Login.route) { inclusive = true }
                                    launchSingleTop = true
                                }
                            },
                            onOpenPrivacy = {
                                navController.navigate(Screen.PrivacyPolicy.route)
                            }
                        )
                    }
                    composable(Screen.Explore.route) {
                        ExploreScreen(
                            viewModel = shopViewModel,
                            // Single source lang — kol screens kayakhdo mn AuthViewModel.
                            lang = lang,
                            onNavigateToProfile = { merchantId ->
                                if (merchantId == authViewModel.currentUser.value?.id) {
                                    navController.navigate(Screen.Profile.route) {
                                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                } else {
                                    navController.navigate(Screen.MerchantProfile.createRoute(merchantId))
                                }
                            },
                            onProductClick = { productId ->
                                navController.navigate(Screen.ProductDetails.createRoute(productId))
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
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true; inclusive = false }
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
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true; inclusive = false }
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
                                if (merchantId == authViewModel.currentUser.value?.id) {
                                    navController.navigate(Screen.Profile.route) {
                                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                } else {
                                    navController.navigate(Screen.MerchantProfile.createRoute(merchantId))
                                }
                            }
                        )
                    }
                    composable(Screen.Orders.route) {
                        com.example.ui.screens.OrdersScreen(
                            onBack = { navController.popBackStack() },
                            onProductClick = { productId ->
                                navController.navigate(Screen.ProductDetails.createRoute(productId))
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
                            },
                            onReelClick = { reelId ->
                                navController.navigate(Screen.ReelView.createRoute(reelId))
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
                                navController.navigate(Screen.ReelView.createRoute(reelId))
                            }
                        )
                    }
                    composable(Screen.ReelView.route) { backStackEntry ->
                        val reelId = backStackEntry.arguments?.getString("reelId") ?: return@composable
                        ReelViewScreen(
                            reelId = reelId,
                            viewModel = shopViewModel,
                            lang = lang,
                            onBack = { navController.popBackStack() },
                            onNavigateToProfile = { merchantId ->
                                if (merchantId == authViewModel.currentUser.value?.id) {
                                    navController.navigate(Screen.Profile.route) {
                                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                } else {
                                    navController.navigate(Screen.MerchantProfile.createRoute(merchantId))
                                }
                            },
                            onProductClick = { productId ->
                                navController.navigate(Screen.ProductDetails.createRoute(productId))
                            }
                        )
                    }
                    composable(Screen.ReelEditor.route) {
                        ReelEditorScreen(
                            viewModel = shopViewModel,
                            onPublishSuccess = {
                                navController.navigate(Screen.Home.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true; inclusive = false }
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
                            },
                            onProductClick = { productId ->
                                navController.navigate(Screen.ProductDetails.createRoute(productId))
                            }
                        )
                    }
                    composable(Screen.VoiceCall.route) { backStackEntry ->
                        // Same guarded decode as Chat (raw '%' sequences throw).
                        val callName = try {
                            java.net.URLDecoder.decode(
                                backStackEntry.arguments?.getString("callerName") ?: "User",
                                "UTF-8"
                            )
                        } catch (_: Exception) {
                            backStackEntry.arguments?.getString("callerName") ?: "User"
                        }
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
                        val callName = try {
                            java.net.URLDecoder.decode(
                                backStackEntry.arguments?.getString("callerName") ?: "User",
                                "UTF-8"
                            )
                        } catch (_: Exception) {
                            backStackEntry.arguments?.getString("callerName") ?: "User"
                        }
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
                        // P0 FIX: bare URLDecoder.decode crashes on malformed '%' sequences.
                        val rawEmail = backStackEntry.arguments?.getString("email") ?: ""
                        val email = try {
                            if (rawEmail.isBlank()) "" else java.net.URLDecoder.decode(rawEmail, "UTF-8")
                        } catch (_: Exception) {
                            rawEmail
                        }
                        if (email.isBlank()) return@composable
                        EmailVerificationScreen(
                            email = email,
                            onVerificationSuccess = {
                                navController.navigate(Screen.Home.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { inclusive = true }
                                    launchSingleTop = true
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
                            onNavigateToProfile = { merchantId ->
                                if (merchantId == authViewModel.currentUser.value?.id) {
                                    navController.navigate(Screen.Profile.route) {
                                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true; restoreState = true
                                    }
                                } else {
                                    navController.navigate(Screen.MerchantProfile.createRoute(merchantId))
                                }
                            },
                            onOpenProduct = { scannedId ->
                                // launchSingleTop: opening a product from inside a
                                // product (QR scan) must not stack product/.../...
                                navController.navigate(Screen.ProductDetails.createRoute(scannedId)) {
                                    launchSingleTop = true
                                }
                            },
                            onBarcodeClick = { pid ->
                                navController.navigate(Screen.BarcodeDetail.createRoute(pid))
                            },
                            onNavigateToChat = { convId, otherId, otherName, otherAvatar ->
                                navController.navigate(Screen.Chat.createRoute(convId, otherId, otherName, otherAvatar))
                            }
                        )
                    }
                    composable(Screen.BarcodeDetail.route) { backStackEntry ->
                        val productId = backStackEntry.arguments?.getString("productId") ?: ""
                        com.example.ui.screens.BarcodeDetailScreen(
                            productId = productId,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(Screen.QrScanner.route) { backStackEntry ->
                        val allProducts by productViewModel.products.collectAsStateWithLifecycle()
                        val allMerchants by shopViewModel.allMerchants.collectAsStateWithLifecycle()
                        val currentUser by shopViewModel.currentUser.collectAsStateWithLifecycle()
                        val followingIds by shopViewModel.followingIds.collectAsStateWithLifecycle()
                        val expectQrResult = navController.previousBackStackEntry?.savedStateHandle?.get<Boolean>("qr_pending") == true
                        QrScannerScreen(
                            products = allProducts,
                            merchants = allMerchants,
                            currentUserId = currentUser?.id ?: "",
                            followingIds = followingIds,
                            onFollowToggle = { shopViewModel.toggleFollow(it) },
                            onBack = { navController.popBackStack() },
                            onOpenProduct = { scannedId ->
                                navController.popBackStack()
                                navController.navigate(Screen.ProductDetails.createRoute(scannedId))
                            },
                            onOpenMerchant = { merchantId ->
                                navController.popBackStack()
                                navController.navigate(Screen.MerchantProfile.createRoute(merchantId))
                            },
                            onQrCaptured = if (expectQrResult) { raw ->
                                navController.previousBackStackEntry?.savedStateHandle?.set("qr_value", raw)
                                navController.popBackStack()
                            } else null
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
                    composable(Screen.DeliveryCompanies.route) {
                        DeliveryCompaniesScreen(
                            lang = lang,
                            isDarkTheme = authViewModel.isDarkTheme.collectAsStateWithLifecycle().value,
                            onToggleTheme = { authViewModel.toggleDarkTheme(!authViewModel.isDarkTheme.value) },
                            onLanguageChange = { authViewModel.setLanguage(it) },
                            onBack = { navController.popBackStack() }
                        )
                    }
                    // P1 FIX: previously dead screens (no route) — now reachable.
                    composable(Screen.CategoriesBrowser.route) {
                        CategoriesBrowserScreen(
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(Screen.EditProfile.route) {
                        EditProfileScreen(
                            onBack = { navController.popBackStack() }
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
                // Root-cause fix: peerId was dropped here, so the call screens
                // received userId="" and issued createCall("").
                navController.navigate(
                    if (session.callType == "video") {
                        Screen.VideoCall.createRoute(session.peerName, session.peerInitial, session.peerId)
                    } else {
                        Screen.VoiceCall.createRoute(session.peerName, session.peerInitial, session.peerId)
                    }
                )
            }
        )
    }
}

// ─── Bottom Navigation — dark floating bar bhal design: pill purple l selected,
// + circle f center, reels = play-square, stats = ic_statistik. Order b RTL
// kay3ti (limen): الرئيسية | ريلز | + | الإحصائيات | الملف الشخصي.
@Composable
fun AppBottomNavigation(
    navController: NavHostController,
    currentRoute: String?,
    unreadNotifCount: Int = 0,
    lang: AppLanguage = AppLanguage.ARABIC,
    onAddClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(70.dp)
                .shadow(8.dp, RoundedCornerShape(28.dp))
                .clip(RoundedCornerShape(28.dp))
                .background(Color(0xFF17171F))
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // الرئيسية
            BottomNavPillItem(
                label = Localization.getString("nav_home", lang),
                selected = currentRoute == Screen.Home.route,
                onClick = {
                    navController.navigate(Screen.Home.route) {
                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true; restoreState = true
                    }
                }
            ) {
                Icon(imageVector = Icons.Default.Home, contentDescription = null, modifier = Modifier.size(24.dp))
            }
            // ريلز
            BottomNavPillItem(
                label = Localization.getString("nav_reels", lang),
                selected = currentRoute == Screen.Explore.route,
                onClick = {
                    navController.navigate(Screen.Explore.route) {
                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true; restoreState = true
                    }
                }
            ) {
                ReelsGlyph(label = Localization.getString("nav_reels", lang))
            }
            // زر + (المنتصف)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = "إضافة"
                    ) { onAddClick() },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .shadow(6.dp, CircleShape)
                        .background(
                            Brush.linearGradient(listOf(BrandLight, Color(0xFF6366F1))),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "إضافة",
                        tint = Color.White,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
            // إحصائيات
            BottomNavPillItem(
                label = Localization.getString("nav_stats", lang),
                selected = currentRoute == Screen.Dashboard.route,
                onClick = {
                    navController.navigate(Screen.Dashboard.route) {
                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true; restoreState = true
                    }
                }
            ) {
                Icon(
                    painter = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_statistik),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = Color.Unspecified
                )
            }
            // الملف الشخصي
            BottomNavPillItem(
                label = Localization.getString("nav_profile", lang),
                selected = currentRoute == Screen.Profile.route,
                onClick = {
                    navController.navigate(Screen.Profile.route) {
                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true; restoreState = true
                    }
                }
            ) {
                Icon(imageVector = Icons.Default.Person, contentDescription = null, modifier = Modifier.size(24.dp))
            }
        }
    }
}

@Composable
private fun RowScope.BottomNavPillItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: @Composable () -> Unit
) {
    val contentColor = if (selected) Color.White else Color(0xFF8E8E93)
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) BrandLight else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            CompositionLocalProvider(LocalContentColor provides contentColor) { icon() }
            Text(
                label,
                fontSize = 10.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = contentColor,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ReelsGlyph(label: String) {
    // Play-square bhal design: border + triangle, kaywret lon mn parent pill
    val tint = LocalContentColor.current
    Box(
        modifier = Modifier
            .size(24.dp)
            .clip(RoundedCornerShape(7.dp))
            .border(1.5.dp, tint, RoundedCornerShape(7.dp)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Default.PlayArrow,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(14.dp)
        )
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