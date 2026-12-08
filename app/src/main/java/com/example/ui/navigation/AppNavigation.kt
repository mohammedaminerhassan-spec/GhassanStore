package com.example.ui.navigation
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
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
    val ordersViewModel: com.example.ui.viewmodel.OrdersViewModel = hiltViewModel()
    val navController = rememberNavController()
    val user by authViewModel.currentUser.collectAsStateWithLifecycle()
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val isDarkTheme by authViewModel.isDarkTheme.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val introPrefs = remember { context.getSharedPreferences("ghassan_intro_prefs", Context.MODE_PRIVATE) }
    var showSplash by rememberSaveable {
        mutableStateOf(!introPrefs.getBoolean("has_seen_intro_splash", false))
    }
    val notifications by notificationViewModel.notifications.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val unreadNotifCount by remember {
        derivedStateOf { notifications.count { !it.isRead } }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        if (showSplash) {
        SplashScreen(
            onVideoEnd = {
                introPrefs.edit().putBoolean("has_seen_intro_splash", true).apply()
                showSplash = false
            },
            onLoginClick = {
                introPrefs.edit().putBoolean("has_seen_intro_splash", true).apply()
                showSplash = false
            }
        )
    } else {
        var showAddDialog by rememberSaveable { mutableStateOf(false) }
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
                    Screen.Merchants.route,
                    Screen.Dashboard.route,
                    Screen.Profile.route
                )
            }
            val showBar = user != null && currentRoute in bottomBarRoutes
            Scaffold(
                containerColor = LocalAppColors.current.background,
                bottomBar = {
                    AnimatedVisibility(
                        visible = showBar,
                        enter = slideInVertically(
                            initialOffsetY = { it },
                            animationSpec = androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                        ) + fadeIn(animationSpec = androidx.compose.animation.core.tween(200)),
                        exit = slideOutVertically(
                            targetOffsetY = { it },
                            animationSpec = androidx.compose.animation.core.tween(180, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                        ) + fadeOut(animationSpec = androidx.compose.animation.core.tween(140))
                    ) {
                        AppBottomNavigation(
                            navController = navController,
                            currentRoute = currentRoute,
                            unreadNotifCount = unreadNotifCount,
                            lang = lang,
                            isProfessional = user?.isProfessional == true,
                            onAddClick = { showAddDialog = true }
                        )
                    }
                }
            ) { innerPadding ->
                if (showAddDialog) {
                    AddProductBottomSheet(navController = navController, onDismiss = { showAddDialog = false })
                }
                // NavHost builds its graph once. Re-keying startDestination on
                // `user` reset the graph whenever the session flickered (e.g.
                // an offline restore), dropping the user on Login even with a
                // valid local session. Navigation is handled by the effect below.
                val startDestination = remember { if (user == null) Screen.Login.route else Screen.Home.route }
                fun isPublicRoute(route: String?): Boolean {
                    if (route == null) return true
                    if (route == Screen.Login.route) return true
                    if (route.startsWith("forgot_password")) return true
                    if (route.startsWith("privacy_policy")) return true
                    if (route.startsWith("email_verification")) return true
                    return false
                }
LaunchedEffect(user, currentRoute) {
                        if (user == null) {
                            if (currentRoute != null && !isPublicRoute(currentRoute) && currentRoute != Screen.Login.route) {
                                navController.navigate(Screen.Login.route) {
                                    popUpTo(navController.graph.id) { inclusive = true }
                                    launchSingleTop = true
                                }
                            }
                        } else if (currentRoute == Screen.Login.route) {
                            navController.navigate(Screen.Home.route) {
                                popUpTo(Screen.Login.route) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }
                LaunchedEffect(user?.id) {
                    if (user == null) authViewModel.clearResults()
                }
                // The drawer/bottom-bar badge reads NotificationViewModel, so
                // make sure its source is refreshed whenever the session changes.
                LaunchedEffect(user?.id) {
                    if (user != null) notificationViewModel.fetchNotifications()
                }
                val deepLink by com.example.data.push.DeepLinkManager.pending.collectAsStateWithLifecycle()
                LaunchedEffect(deepLink, user?.id) {
                    val target = deepLink ?: return@LaunchedEffect
                    val currentUser = user ?: return@LaunchedEffect
                    val navigated = try {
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
                        true
                    } catch (e: Exception) {
                        android.util.Log.e("AppNavigation", "Failed to navigate deep link: $target", e)
                        false
                    }
                    // Keep the event pending when navigation failed so it can be
                    // retried instead of being silently lost.
                    if (navigated) com.example.data.push.DeepLinkManager.consume()
                }
                val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
                val dir = if (isRtl) -1 else 1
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
                            slideInHorizontally(initialOffsetX = { dir * (it / 5) }, animationSpec = tween(180)) +
                            fadeIn(animationSpec = tween(150)) +
                            scaleIn(initialScale = 0.98f, animationSpec = tween(180))
                        },
                        exitTransition = {
                            slideOutHorizontally(targetOffsetX = { -dir * (it / 5) }, animationSpec = tween(150)) +
                            fadeOut(animationSpec = tween(120)) +
                            scaleOut(targetScale = 0.98f, animationSpec = tween(150))
                        },
                        popEnterTransition = {
                            slideInHorizontally(initialOffsetX = { -dir * (it / 5) }, animationSpec = tween(180)) +
                            fadeIn(animationSpec = tween(150)) +
                            scaleIn(initialScale = 0.98f, animationSpec = tween(180))
                        },
                        popExitTransition = {
                            slideOutHorizontally(targetOffsetX = { dir * (it / 5) }, animationSpec = tween(150)) +
                            fadeOut(animationSpec = tween(120)) +
                            scaleOut(targetScale = 0.98f, animationSpec = tween(150))
                        }
                    ) {
                    composable(Screen.Home.route) {
                        HomeScreen(
                            productViewModel = productViewModel,
                            authViewModel = authViewModel,
                            onNavigateToChat = { navController.navigate(Screen.Messages.route) },
                            onProductClick = { productId ->
                                navController.navigate(Screen.ProductDetails.createRoute(productId))
                            },
                            onOpenDrawer = { scope.launch { drawerState.open() } },
                            onOpenQrScanner = {
                                navController.navigate(Screen.QrScanner.route) { launchSingleTop = true }
                            },
                            onOrdersClick = {
                                navController.navigate(Screen.Orders.route) { launchSingleTop = true }
                            },
                            onOpenCategories = {
                                navController.navigate(Screen.CategoriesBrowser.route) { launchSingleTop = true }
                            },
                            ordersViewModel = ordersViewModel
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
                            onNavigateToForgotPassword = { email ->
                                navController.navigate(Screen.ForgotPassword.createRoute(email)) {
                                    launchSingleTop = true
                                }
                            },
                            onOpenPrivacy = {
                                navController.navigate(Screen.PrivacyPolicy.route)
                            }
                        )
                    }
                    composable(
                        route = Screen.ForgotPassword.route,
                        arguments = listOf(
                            androidx.navigation.navArgument("email") {
                                type = androidx.navigation.NavType.StringType
                                defaultValue = ""
                            }
                        )
                    ) { backStackEntry ->
                        // Navigation already Uri-decodes route arguments. A
                        // second URLDecoder pass turned '+' into a space and
                        // corrupted emails such as user+tag@gmail.com.
                        val email = backStackEntry.arguments?.getString("email") ?: ""
                        ForgotPasswordScreen(
                            email = email,
                            authViewModel = authViewModel,
                            onBack = { navController.popBackStack() },
                            onResetComplete = {
                                navController.navigate(Screen.Home.route) {
                                    popUpTo(Screen.Login.route) { inclusive = true }
                                    launchSingleTop = true
                                }
                            }
                        )
                    }
                    composable(Screen.Explore.route) {
                        ExploreScreen(
                            viewModel = shopViewModel,
                            lang = lang,
                            onNavigateToProfile = { merchantId ->
                                if (merchantId == user?.id) {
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
                            onNavigateToAccountSettings = { navController.navigate(Screen.AccountSettings.route) },
                            onNavigateToProfessionalMode = {
                                navController.navigate(Screen.ProfessionalMode.route) { launchSingleTop = true }
                            }
                        )
                    }
                    composable(Screen.ProfessionalMode.route) {
                        ProfessionalModeScreen(
                            authViewModel = authViewModel,
                            onBack = { navController.popBackStack() },
                            onActivated = {
                                navController.popBackStack(Screen.Home.route, inclusive = false)
                            }
                        )
                    }
                    composable(Screen.AccountSettings.route) {
                        AccountSettingsScreen(
                            authViewModel = authViewModel,
                            shopViewModel = shopViewModel,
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
                            },
                            onReelClick = { reelId ->
                                navController.navigate(Screen.ReelView.createRoute(reelId))
                            }
                        )
                    }
                    composable(Screen.Merchants.route) {
                        MerchantsScreen(
                            viewModel = shopViewModel,
                            authViewModel = authViewModel,
                            onMerchantClick = { merchantId ->
                                if (merchantId == user?.id) {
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
                            ordersViewModel = ordersViewModel,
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
                            authViewModel = authViewModel,
                            productViewModel = productViewModel,
                            reelViewModel = reelViewModel,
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
                                if (merchantId == user?.id) {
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
                            onPublishSuccess = { reelId ->
                                navController.navigate(Screen.ReelTracking.createRoute(reelId)) {
                                    popUpTo(Screen.ReelEditor.route) { inclusive = true }
                                    launchSingleTop = true
                                }
                            },
                            onCancel = { navController.popBackStack() }
                        )
                    }
                    composable(Screen.Notifications.route) {
                        NotificationsScreen(
                            notificationViewModel = notificationViewModel,
                            onBack = { navController.popBackStack() },
                            onNotificationClick = { notif ->
                                notificationViewModel.markAsRead(notif.id)
                                when (notif.type.lowercase()) {
                                    "order" -> navController.navigate(Screen.Orders.route) { launchSingleTop = true }
                                    "message", "chat", "new_message" -> {
                                        val cid = notif.metadata["conversation_id"]
                                            ?: notif.metadata["conversationId"]
                                            ?: ""
                                        if (cid.isNotBlank()) {
                                            navController.navigate(Screen.Chat.createRoute(cid)) { launchSingleTop = true }
                                        } else {
                                            navController.navigate(Screen.Messages.route) { launchSingleTop = true }
                                        }
                                    }
                                    "follow" -> {
                                        val uid = notif.metadata["actor_id"]
                                            ?: notif.metadata["follower_id"]
                                            ?: notif.metadata["user_id"]
                                            ?: ""
                                        if (uid.isNotBlank()) {
                                            navController.navigate(Screen.MerchantProfile.createRoute(uid)) { launchSingleTop = true }
                                        } else {
                                            navController.navigate(Screen.Merchants.route) { launchSingleTop = true }
                                        }
                                    }
                                    "like", "comment", "reel", "new_reel" -> {
                                        val rid = notif.metadata["reel_id"]
                                            ?: notif.metadata["reelId"]
                                            ?: ""
                                        if (rid.isNotBlank()) {
                                            navController.navigate(Screen.ReelView.createRoute(rid)) { launchSingleTop = true }
                                        }
                                    }
                                    "product", "new_product" -> {
                                        val pid = notif.metadata["product_id"]
                                            ?: notif.metadata["productId"]
                                            ?: ""
                                        if (pid.isNotBlank()) {
                                            navController.navigate(Screen.ProductDetails.createRoute(pid)) { launchSingleTop = true }
                                        }
                                    }
                                    else -> Unit
                                }
                            }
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
                        // Already Uri-decoded by Navigation: do not decode again.
                        val argUserName = backStackEntry.arguments?.getString("otherUserName") ?: ""
                        val argUserAvatar = backStackEntry.arguments?.getString("otherUserAvatar") ?: ""
                        val conversationList by chatViewModel.conversations.collectAsStateWithLifecycle()
                        val currentConv = conversationList.firstOrNull { it.id == convId }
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
                        // Navigation already Uri-decoded this path argument.
                        val callName = backStackEntry.arguments?.getString("callerName") ?: "User"
                        val callInitial = backStackEntry.arguments?.getString("callerInitial") ?: "?"
                        val callUserId = backStackEntry.arguments?.getString("userId") ?: ""
                        VoiceCallScreen(
                            callerName = callName,
                            callerInitial = callInitial,
                            userId = callUserId,
                            lang = lang,
                            onEndCall = { navController.popBackStack() },
                            onBack = { navController.popBackStack() },
                            onSwitchToVideo = {
                                navController.popBackStack()
                                navController.navigate(Screen.VideoCall.createRoute(callName, callInitial, callUserId))
                            }
                        )
                    }
                    composable(Screen.VideoCall.route) { backStackEntry ->
                        // Navigation already Uri-decoded this path argument.
                        val callName = backStackEntry.arguments?.getString("callerName") ?: "User"
                        val callInitial = backStackEntry.arguments?.getString("callerInitial") ?: "?"
                        val callUserId = backStackEntry.arguments?.getString("userId") ?: ""
                        VideoCallScreen(
                            callerName = callName,
                            callerInitial = callInitial,
                            userId = callUserId,
                            lang = lang,
                            onEndCall = { navController.popBackStack() },
                            onBack = { navController.popBackStack() },
                            onSwitchToVoice = {
                                navController.popBackStack()
                                navController.navigate(Screen.VoiceCall.createRoute(callName, callInitial, callUserId))
                            }
                        )
                    }
                    composable(Screen.EmailVerification.route) { backStackEntry ->
                        // Already Uri-decoded by Navigation.
                        val email = backStackEntry.arguments?.getString("email") ?: ""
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
                            shopViewModel = shopViewModel,
                            productId = productId,
                            onBack = { navController.popBackStack() },
                            onNavigateToProfile = { merchantId ->
                                if (merchantId == user?.id) {
                                    navController.navigate(Screen.Profile.route) {
                                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true; restoreState = true
                                    }
                                } else {
                                    navController.navigate(Screen.MerchantProfile.createRoute(merchantId))
                                }
                            },
                            onOpenProduct = { scannedId ->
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
                            productViewModel = productViewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(Screen.QrScanner.route) { backStackEntry ->
                        val allProducts by productViewModel.products.collectAsStateWithLifecycle()
                        val allMerchants by shopViewModel.allMerchants.collectAsStateWithLifecycle()
                        val currentUser by shopViewModel.currentUser.collectAsStateWithLifecycle()
                        val followingIds by shopViewModel.followingIds.collectAsStateWithLifecycle()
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
                            // No screen ever set "qr_pending", so the previous
                            // result-passing branch was unreachable dead code.
                            onQrCaptured = null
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
                            authViewModel = authViewModel,
                            productViewModel = productViewModel,
                            reelViewModel = reelViewModel,
                            onBack = { navController.popBackStack() },
                            onNavigateToSubscription = {
                                navController.navigate(Screen.Subscription.route)
                            }
                        )
                    }
                    composable(Screen.DeliveryCompanies.route) {
                        DeliveryCompaniesScreen(
                            lang = lang,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(Screen.CategoriesBrowser.route) {
                        CategoriesBrowserScreen(
                            productViewModel = productViewModel,
                            authViewModel = authViewModel,
                            onBack = { navController.popBackStack() },
                            onProductClick = { productId ->
                                navController.navigate(Screen.ProductDetails.createRoute(productId))
                            }
                        )
                    }
                    composable(Screen.EditProfile.route) {
                        EditProfileScreen(
                            profileViewModel = profileViewModel,
                            authViewModel = authViewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(
                        route = Screen.ReelTracking.route,
                        arguments = listOf(
                            androidx.navigation.navArgument("reelId") { type = androidx.navigation.NavType.StringType }
                        )
                    ) { backStackEntry ->
                        val reelId = backStackEntry.arguments?.getString("reelId") ?: return@composable
                        ReelTrackingScreen(
                            reelId = reelId,
                            viewModel = shopViewModel,
                            reelViewModel = reelViewModel,
                            onDone = {
                                navController.navigate(Screen.Home.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true; inclusive = false }
                                    launchSingleTop = true
                                }
                            },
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
@Composable
fun AppBottomNavigation(
    navController: NavHostController,
    currentRoute: String?,
    unreadNotifCount: Int = 0,
    lang: AppLanguage = AppLanguage.ARABIC,
    isProfessional: Boolean = false,
    onAddClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val appContext = LocalContext.current.applicationContext
    NavigationBar(
        modifier = modifier.fillMaxWidth(),
        containerColor = LocalAppColors.current.surface,
        contentColor = LocalAppColors.current.onSurface,
        tonalElevation = 3.dp
    ) {
        NavigationBarItem(
            selected = currentRoute == Screen.Home.route,
            onClick = {
                navController.navigate(Screen.Home.route) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true; restoreState = true
                }
            },
            icon = { Icon(Icons.Default.Home, contentDescription = null) },
            label = { Text(Localization.getString("nav_home", lang), style = MaterialTheme.typography.labelSmall) },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = Brand,
                selectedTextColor = Brand,
                indicatorColor = Brand.copy(alpha = 0.12f),
                unselectedIconColor = LocalAppColors.current.onSurfaceMuted,
                unselectedTextColor = LocalAppColors.current.onSurfaceMuted
            )
        )
        NavigationBarItem(
            selected = currentRoute == Screen.Explore.route,
            onClick = {
                try { com.example.data.media.ExoPlayerCache.shared(appContext) } catch (_: Exception) {}
                navController.navigate(Screen.Explore.route) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true; restoreState = true
                }
            },
            icon = { Icon(Icons.Default.OndemandVideo, contentDescription = null) },
            label = { Text(Localization.getString("nav_reels", lang), style = MaterialTheme.typography.labelSmall) },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = Brand,
                selectedTextColor = Brand,
                indicatorColor = Brand.copy(alpha = 0.12f),
                unselectedIconColor = LocalAppColors.current.onSurfaceMuted,
                unselectedTextColor = LocalAppColors.current.onSurfaceMuted
            )
        )
        if (isProfessional) {
            NavigationBarItem(
                selected = false,
                onClick = onAddClick,
                icon = {
                    Surface(
                        shape = CircleShape,
                        color = Brand,
                        modifier = Modifier.size(44.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = Localization.getString("nav_add", lang),
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                },
                label = {},
                alwaysShowLabel = false,
                colors = NavigationBarItemDefaults.colors(
                    indicatorColor = Color.Transparent
                )
            )
            NavigationBarItem(
                selected = currentRoute == Screen.Dashboard.route,
                onClick = {
                    navController.navigate(Screen.Dashboard.route) {
                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true; restoreState = true
                    }
                },
                icon = { Icon(Icons.Default.BarChart, contentDescription = null) },
                label = { Text(Localization.getString("nav_stats", lang), style = MaterialTheme.typography.labelSmall) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Brand,
                    selectedTextColor = Brand,
                    indicatorColor = Brand.copy(alpha = 0.12f),
                    unselectedIconColor = LocalAppColors.current.onSurfaceMuted,
                    unselectedTextColor = LocalAppColors.current.onSurfaceMuted
                )
            )
        } else {
            NavigationBarItem(
                selected = currentRoute == Screen.Merchants.route,
                onClick = {
                    navController.navigate(Screen.Merchants.route) {
                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true; restoreState = true
                    }
                },
                icon = { Icon(Icons.Default.Storefront, contentDescription = null) },
                label = { Text(Localization.getString("stores", lang), style = MaterialTheme.typography.labelSmall) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Brand,
                    selectedTextColor = Brand,
                    indicatorColor = Brand.copy(alpha = 0.12f),
                    unselectedIconColor = LocalAppColors.current.onSurfaceMuted,
                    unselectedTextColor = LocalAppColors.current.onSurfaceMuted
                )
            )
        }
        NavigationBarItem(
            selected = currentRoute == Screen.Profile.route,
            onClick = {
                navController.navigate(Screen.Profile.route) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true; restoreState = true
                }
            },
            icon = { Icon(Icons.Default.Person, contentDescription = null) },
            label = { Text(Localization.getString("nav_profile", lang), style = MaterialTheme.typography.labelSmall) },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = Brand,
                selectedTextColor = Brand,
                indicatorColor = Brand.copy(alpha = 0.12f),
                unselectedIconColor = LocalAppColors.current.onSurfaceMuted,
                unselectedTextColor = LocalAppColors.current.onSurfaceMuted
            )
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
    }
}
