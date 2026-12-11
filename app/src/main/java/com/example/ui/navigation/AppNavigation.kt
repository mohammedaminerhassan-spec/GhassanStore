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
    // Only AuthViewModel is created up-front (the session gate below needs
    // sessionResolved; its init does no WS/fetch work). Chat (WS connect in
    // init), Notification (fetch in init) and Shop (Room collectors + sync)
    // VMs are created ONLY in the post-splash branch below, so none of their
    // init work runs during splash/login. Product/Reel/AI/Profile/Orders
    // VMs remain destination-owned via hiltViewModel() defaults.
    val authViewModel: AuthViewModel = hiltViewModel()
    val navController = rememberNavController()
    val user by authViewModel.currentUser.collectAsStateWithLifecycle()
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val isDarkTheme by authViewModel.isDarkTheme.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Intro-splash flag read off composition (IO produceState, was:
    // SharedPreferences binder IPC inside remember during composition).
    val hasSeenIntro by produceState<Boolean?>(initialValue = null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            context.getSharedPreferences("ghassan_intro_prefs", Context.MODE_PRIVATE)
                .getBoolean("has_seen_intro_splash", false)
        }
    }
    var splashDismissed by rememberSaveable { mutableStateOf(false) }
    val showIntroSplash = hasSeenIntro == false && !splashDismissed
    val introPrefs = remember { context.getSharedPreferences("ghassan_intro_prefs", Context.MODE_PRIVATE) }
    // Session gate (H8): currentUser starts null while the session restores
    // async, so capturing startDestination on first composition flashed
    // Login for returning users. Hold the splash surface until the data
    // layer reports the persisted outcome (SessionState.sessionResolved —
    // true for signed-in AND guest outcomes); a generous timeout remains
    // only as a safety net if restore somehow never completes.
    val sessionResolved by authViewModel.sessionResolved.collectAsStateWithLifecycle()
    var settleTimedOut by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(6000)
        settleTimedOut = true
    }
    val sessionSettled = sessionResolved || settleTimedOut
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    Box(modifier = Modifier.fillMaxSize()) {
        if (showIntroSplash || hasSeenIntro == null || !sessionSettled) {
        if (showIntroSplash) {
        SplashScreen(
            onVideoEnd = {
                introPrefs.edit().putBoolean("has_seen_intro_splash", true).apply()
                splashDismissed = true
            },
            onLoginClick = {
                introPrefs.edit().putBoolean("has_seen_intro_splash", true).apply()
                splashDismissed = true
            }
        )
        } else {
            // Session still restoring after the video splash: keep the splash
            // surface (logo + text state) instead of a bare spinner, and
            // never flash Login (H8).
            Box(
                modifier = Modifier.fillMaxSize().background(LocalAppColors.current.background),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    com.example.ui.components.AppLogoMini(size = 72.dp, corner = 20.dp)
                    Text(
                        text = "جاري تحميل الجلسة…",
                        color = LocalAppColors.current.onSurfaceMuted,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    CircularProgressIndicator(color = BrandLight)
                }
            }
        }
    } else {
        // Post-splash: session-wide VMs are created HERE only (see top note).
        val chatViewModel: ChatViewModel = hiltViewModel()
        val notificationViewModel: NotificationViewModel = hiltViewModel()
        val shopViewModel: com.example.ui.viewmodel.ShopViewModel = hiltViewModel()
        val notifications by notificationViewModel.notifications.collectAsStateWithLifecycle()
        val unreadNotifCount by remember {
            derivedStateOf { notifications.count { !it.isRead } }
        }
        // Central single-top navigation helper for AppNav lambdas.
        fun navigateSingle(route: String) {
            navController.navigate(route) { launchSingleTop = true }
        }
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
                        user = user,
                        lang = lang,
                        navController = navController,
                        unreadNotifCount = unreadNotifCount,
                        onCloseDrawer = { scope.launch { drawerState.close() } },
                        onShowPrivacy = { navController.navigate(Screen.PrivacyPolicy.route) },
                        onLoginClick = { navigateSingle(Screen.Login.route) },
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
                // Keyed on sessionResolved: this branch first composes only
                // after the session settled, so reading `user` here is stable
                // for the one-time NavHost graph build. (Re-keying later
                // resets the graph on session flicker — the effect below
                // owns subsequent login/logout routing.)
                val startDestination = if (!sessionResolved) Screen.Login.route
                    else if (user == null) Screen.Login.route else Screen.Home.route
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
                                if (uid == currentUser.id) navigateSingle(Screen.Profile.route)
                                else navigateSingle(Screen.MerchantProfile.createRoute(uid))
                            }
                            is com.example.data.push.DeepLinkManager.Target.Reel ->
                                navigateSingle(Screen.ReelView.createRoute(target.reelId))
                            is com.example.data.push.DeepLinkManager.Target.Product ->
                                navigateSingle(Screen.ProductDetails.createRoute(target.productId))
                            is com.example.data.push.DeepLinkManager.Target.Chat ->
                                // DeepLinkManager.Target.Chat carries only the
                                // conversationId (no name/avatar fields), so
                                // the Chat route resolves them from the
                                // conversation list below — nothing to add here.
                                navigateSingle(Screen.Chat.createRoute(target.conversationId))
                            is com.example.data.push.DeepLinkManager.Target.Orders ->
                                navigateSingle(Screen.Orders.route)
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
                        // No scale: scaling full-screen video/chat layers was
                        // costly and jarring. Media destinations below use
                        // fade-only transitions.
                        enterTransition = {
                            slideInHorizontally(initialOffsetX = { dir * (it / 5) }, animationSpec = tween(180)) +
                            fadeIn(animationSpec = tween(150))
                        },
                        exitTransition = {
                            slideOutHorizontally(targetOffsetX = { -dir * (it / 5) }, animationSpec = tween(150)) +
                            fadeOut(animationSpec = tween(120))
                        },
                        popEnterTransition = {
                            slideInHorizontally(initialOffsetX = { -dir * (it / 5) }, animationSpec = tween(180)) +
                            fadeIn(animationSpec = tween(150))
                        },
                        popExitTransition = {
                            slideOutHorizontally(targetOffsetX = { dir * (it / 5) }, animationSpec = tween(150)) +
                            fadeOut(animationSpec = tween(120))
                        }
                    ) {
                    composable(Screen.Home.route) {
                        HomeScreen(
                            authViewModel = authViewModel,
                            onNavigateToChat = { navController.navigate(Screen.Messages.route) },
                            onProductClick = { productId ->
                                navController.navigate(Screen.ProductDetails.createRoute(productId))
                            },
                            onOpenDrawer = { scope.launch { drawerState.open() } },
                            onOrdersClick = { navigateSingle(Screen.Orders.route) },
                            onOpenCategories = { navigateSingle(Screen.CategoriesBrowser.route) }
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
                                navigateSingle(Screen.ForgotPassword.createRoute(email))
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
                            authViewModel = authViewModel,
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
                            onNavigateToContentManagement = { navController.navigate(Screen.ContentManagement.route) },
                            onNavigateToSubscription = { navController.navigate(Screen.Subscription.route) },
                            onOpenProduct = { navController.navigate(Screen.ProductDetails.createRoute(it)) },
                            onOpenReel = { navController.navigate(Screen.ReelView.createRoute(it)) }
                        )
                    }
                    composable(Screen.ContentManagement.route) {
                        ContentManagementScreen(
                            onBack = { navController.popBackStack() },
                            onNavigateToReelEditor = { navController.navigate(Screen.ReelEditor.route) },
                            initialOpenAddProduct = false,
                            onPublishSuccess = {
                                navController.navigate(Screen.Home.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true; inclusive = false }
                                    launchSingleTop = true
                                }
                            },
                            onNavigateToAddProduct = { navigateSingle(Screen.AddProduct.route) }
                        )
                    }
                    composable(Screen.AddProduct.route) {
                        AddProductScreen(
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
                            onNavigateToProfessionalMode = { navigateSingle(Screen.ProfessionalMode.route) }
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
                            shopViewModel = shopViewModel,
                            authViewModel = authViewModel,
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
                            authViewModel = authViewModel,
                            onNavigateToSettings = { navController.navigate(Screen.Settings.route) },
                            onProductClick = { productId ->
                                navController.navigate(Screen.ProductDetails.createRoute(productId))
                            },
                            onReelClick = { reelId ->
                                navController.navigate(Screen.ReelView.createRoute(reelId))
                            },
                            onNavigateToAddProduct = { navController.navigate(Screen.AddProduct.route) },
                            onNavigateToReelEditor = { navController.navigate(Screen.ReelEditor.route) }
                        )
                    }
                    composable(
                        Screen.ReelView.route,
                        enterTransition = { fadeIn(animationSpec = tween(180)) },
                        exitTransition = { fadeOut(animationSpec = tween(140)) },
                        popEnterTransition = { fadeIn(animationSpec = tween(180)) },
                        popExitTransition = { fadeOut(animationSpec = tween(140)) }
                    ) { backStackEntry ->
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
                                // Mapping (only where a route exists; unknown
                                // types / missing ids no-op): order->Orders,
                                // message/chat->Chat(cid) or Messages list,
                                // follow->MerchantProfile(uid) or Merchants,
                                // like/comment/reel->ReelView(rid),
                                // product->ProductDetails(pid).
                                when (notif.type.lowercase()) {
                                    "order" -> navigateSingle(Screen.Orders.route)
                                    "message", "chat", "new_message" -> {
                                        val cid = notif.metadata["conversation_id"]
                                            ?: notif.metadata["conversationId"]
                                            ?: ""
                                        if (cid.isNotBlank()) {
                                            navigateSingle(Screen.Chat.createRoute(cid))
                                        } else {
                                            navigateSingle(Screen.Messages.route)
                                        }
                                    }
                                    "follow" -> {
                                        val uid = notif.metadata["actor_id"]
                                            ?: notif.metadata["follower_id"]
                                            ?: notif.metadata["user_id"]
                                            ?: ""
                                        if (uid.isNotBlank()) {
                                            navigateSingle(Screen.MerchantProfile.createRoute(uid))
                                        } else {
                                            navigateSingle(Screen.Merchants.route)
                                        }
                                    }
                                    "like", "comment", "reel", "new_reel" -> {
                                        val rid = notif.metadata["reel_id"]
                                            ?: notif.metadata["reelId"]
                                            ?: ""
                                        if (rid.isNotBlank()) {
                                            navigateSingle(Screen.ReelView.createRoute(rid))
                                        }
                                    }
                                    "product", "new_product" -> {
                                        val pid = notif.metadata["product_id"]
                                            ?: notif.metadata["productId"]
                                            ?: ""
                                        if (pid.isNotBlank()) {
                                            navigateSingle(Screen.ProductDetails.createRoute(pid))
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
                        enterTransition = { fadeIn(animationSpec = tween(180)) },
                        exitTransition = { fadeOut(animationSpec = tween(140)) },
                        popEnterTransition = { fadeIn(animationSpec = tween(180)) },
                        popExitTransition = { fadeOut(animationSpec = tween(140)) },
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
                            productViewModel = hiltViewModel(),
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
                    composable(
                        Screen.VoiceCall.route,
                        enterTransition = { fadeIn(animationSpec = tween(180)) },
                        exitTransition = { fadeOut(animationSpec = tween(140)) },
                        popEnterTransition = { fadeIn(animationSpec = tween(180)) },
                        popExitTransition = { fadeOut(animationSpec = tween(140)) }
                    ) { backStackEntry ->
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
                    composable(
                        Screen.VideoCall.route,
                        enterTransition = { fadeIn(animationSpec = tween(180)) },
                        exitTransition = { fadeOut(animationSpec = tween(140)) },
                        popEnterTransition = { fadeIn(animationSpec = tween(180)) },
                        popExitTransition = { fadeOut(animationSpec = tween(140)) }
                    ) { backStackEntry ->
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
                                navigateSingle(Screen.ProductDetails.createRoute(scannedId))
                            },
                            onBarcodeClick = { pid ->
                                navController.navigate(Screen.BarcodeDetail.createRoute(pid))
                            },
                            onNavigateToChat = { convId, otherId, otherName, otherAvatar ->
                                navController.navigate(Screen.Chat.createRoute(convId, otherId, otherName, otherAvatar))
                            },
                            onNavigateToOrders = { navigateSingle(Screen.Orders.route) }
                        )
                    }
                    composable(Screen.BarcodeDetail.route) { backStackEntry ->
                        val productId = backStackEntry.arguments?.getString("productId") ?: ""
                        com.example.ui.screens.BarcodeDetailScreen(
                            productId = productId,
                            onBack = { navController.popBackStack() }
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
                            authViewModel = authViewModel,
                            shopViewModel = shopViewModel,
                            onBack = { navController.popBackStack() }
                            // onNavigateToSubscription dropped: J removed the
                            // param from AiChatScreen (premium now read-only there).
                        )
                    }
                    composable(Screen.CategoriesBrowser.route) {
                        CategoriesBrowserScreen(
                            authViewModel = authViewModel,
                            shopViewModel = shopViewModel,
                            onBack = { navController.popBackStack() },
                            onProductClick = { productId ->
                                navController.navigate(Screen.ProductDetails.createRoute(productId))
                            }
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
    lang: AppLanguage = AppLanguage.ARABIC,
    isProfessional: Boolean = false,
    onAddClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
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
        // Stable 5-slot bar: Home | Explore | Add | Merchants-or-Dashboard |
        // Profile. The 4th slot swaps Merchants/Dashboard IN PLACE by account
        // type (was: 4 slots for personal, 5 for professional — the bar
        // visibly reflowed on upgrade).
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
        if (isProfessional) {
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
// (Duplicate launchWhatsAppSupport copy removed — the live one used by the
// drawer is DrawerContent.kt's, in the components package.)
