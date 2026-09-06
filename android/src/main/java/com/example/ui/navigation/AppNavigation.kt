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

                // Senior fix: auth guard — unauthenticated users start at Login, protected routes redirect
                val startDestination = if (user == null) Screen.Login.route else Screen.Home.route
                // Protected routes requiring authentication
                val protectedRoutes = remember {
                    setOf(
                        Screen.Dashboard.route,
                        Screen.ContentManagement.route,
                        Screen.AddProduct.route,
                        Screen.Profile.route,
                        Screen.Favorites.route,
                        Screen.ReelEditor.route,
                        Screen.Notifications.route,
                        Screen.Messages.route,
                        Screen.Chat.route,
                        Screen.VoiceCall.route,
                        Screen.VideoCall.route,
                        Screen.Subscription.route
                    )
                }
                LaunchedEffect(currentRoute, user) {
                    if (user == null && currentRoute != null && protectedRoutes.any { currentRoute.startsWith(it.substringBefore("/{").substringBefore("?")) }) {
                        // Only redirect if not already on Login
                        if (currentRoute != Screen.Login.route) {
                            navController.navigate(Screen.Login.route) {
                                popUpTo(startDestination) { inclusive = false }
                                launchSingleTop = true
                            }
                        }
                    }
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
                    composable(Screen.AddProduct.route) { backStackEntry ->
                        val scannedQr by backStackEntry.savedStateHandle.getStateFlow("qr_value", "").collectAsStateWithLifecycle()
                        AddProductScreen(
                            productViewModel = productViewModel,
                            onBack = { navController.popBackStack() },
                            onSuccess = {
                                navController.navigate(Screen.Home.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true; inclusive = false }
                                    launchSingleTop = true
                                }
                            },
                            scannedQrValue = scannedQr,
                            onOpenQrScanner = {
                                backStackEntry.savedStateHandle["qr_pending"] = true
                                navController.navigate(Screen.QrScanner.route) { launchSingleTop = true }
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

// ─── Bottom Navigation Bar — now split: DrawerContent → components/DrawerContent.kt, AddProductBottomSheet → components/AddProductBottomSheet.kt
// Remaining bottom nav kept here for tight navController coupling but cleaned (no god logic)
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
        // ريلز — Custom Clapperboard SVG bhal sora (gradient Reels image)
        BottomNavReelsItem(
            label = Localization.getString("nav_reels", lang),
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
        // إحصائيات — Statistik (SVG mdbot kima sora: bars + arrow)
        // P1: label from nav_stats key (FR/EN/AM covered in Localization).
        BottomNavItemWithPainter(
            label = Localization.getString("nav_stats", lang),
            painter = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.ic_statistik),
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
private fun RowScope.BottomNavItemWithPainter(
    label: String,
    painter: androidx.compose.ui.graphics.painter.Painter,
    selected: Boolean,
    onClick: () -> Unit
) {
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        icon = {
            Icon(
                painter = painter,
                contentDescription = label,
                modifier = Modifier.size(26.dp),
                tint = Color.Unspecified
            )
        },
        label = { Text(label, fontSize = 10.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium) },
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
private fun RowScope.BottomNavReelsItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    // Instagram reels SVG nit — rounded rect + play triangle gradient, zwin bzaf
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        icon = {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFFF58529), Color(0xFFDD2A7B), Color(0xFF8134AF), Color(0xFF515BD4))
                        )
                    )
                    .border(1.5.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(7.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = label,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        },
        label = { Text(label, fontSize = 10.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium) },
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
    // P1 a11y: center action previously had contentDescription=null.
    Box(
        modifier = Modifier
            .weight(1f)
            .height(80.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = "إضافة"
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
                contentDescription = "إضافة",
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