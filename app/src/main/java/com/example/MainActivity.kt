package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import com.example.core.security.SecureStorage
import com.example.data.calls.CallRepository
import com.example.data.calls.CallSessionManager
import com.example.data.calls.CallSignaling
import com.example.data.push.MyFirebaseMessagingService
import com.example.ui.navigation.AppNavigation
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ShopViewModel
import androidx.lifecycle.lifecycleScope
import com.google.firebase.messaging.FirebaseMessaging
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Named

import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen

import androidx.lifecycle.compose.collectAsStateWithLifecycle
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var secureStorage: SecureStorage

    @Inject
    @Named("ws_client")
    lateinit var wsClient: okhttp3.OkHttpClient

    private var callIntentState = mutableStateOf<Intent?>(null)

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Android 13+: without POST_NOTIFICATIONS no call notification can be
        // shown, so the callee would never know about the call.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        // Call signaling + notification channels init on app start.
        CallSignaling.init(secureStorage, wsClient)
        MyFirebaseMessagingService.ensureChannels(this)

        // Single entry point for call intents: onCreate seeds the state, the
        // LaunchedEffect below consumes it exactly once. Never call
        // handleOpenCall directly here (it caused double startIncoming).
        callIntentState.value = intent

        setContent {
            val authViewModel: AuthViewModel = hiltViewModel()
            val shopViewModel: ShopViewModel = hiltViewModel()
            val currentUser by authViewModel.currentUser.collectAsStateWithLifecycle()

            // Post-login sync fix: product/reel sync previously ran only in
            // ShopViewModel.init (BEFORE login, no JWT) and never after
            // LoginResult.SUCCESS, so a fresh login showed empty everything
            // until the 15-min WorkManager fired. Fire once per null →
            // non-null transition; reset on logout. Sync must NEVER crash login.
            var lastSyncedUserId by remember { mutableStateOf<String?>(null) }

            // Senior lifecycle fix: Only start WebSocket signaling & push token registration
            // when a valid authenticated user session is active. Stop when logged out.
            LaunchedEffect(currentUser) {
                if (currentUser != null) {
                    CallSignaling.start()
                    FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                        if (task.isSuccessful) {
                            task.result?.let { token ->
                                lifecycleScope.launch(Dispatchers.IO) {
                                    CallRepository.registerPushToken(token)
                                }
                            }
                        }
                    }
                    val userId = currentUser?.id
                    if (userId != null && lastSyncedUserId != userId) {
                        lastSyncedUserId = userId
                        lifecycleScope.launch(Dispatchers.IO) {
                            try { shopViewModel.repository.syncProductsFromServer() } catch (_: Exception) { }
                            try { shopViewModel.repository.syncReelsFromServer() } catch (_: Exception) { }
                            try { shopViewModel.repository.syncMerchantsFromServer() } catch (_: Exception) { }
                        }
                    }
                } else {
                    lastSyncedUserId = null
                    CallSignaling.stop()
                }
            }

            LaunchedEffect(callIntentState.value) {
                callIntentState.value?.let { callIntent ->
                    handleOpenCall(callIntent)
                    handleNotificationDeepLink(callIntent)
                    handlePayPalDeepLink(callIntent, authViewModel, shopViewModel)
                    callIntentState.value = null
                }
            }

            val isDark by authViewModel.isDarkTheme.collectAsStateWithLifecycle()
            val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()

            MyApplicationTheme(darkTheme = isDark, language = lang) {
                val layoutDirection = if (lang.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                    AppNavigation()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        callIntentState.value = intent
    }

    // NOTE: legacy Facebook onActivityResult bridge removed with the native FB SDK.

    override fun onStart() {
        super.onStart()
        com.example.data.calls.AppForeground.isForeground = true
    }

    override fun onStop() {
        super.onStop()
        com.example.data.calls.AppForeground.isForeground = false
    }

    // Opens the incoming-call UI from an FCM notification tap.
    // Supports two formats:
    //  - our own call notification: EXTRA_* extras + action "OPEN_CALL"
    //  - the system notification (app killed/background, raw FCM data keys)
    //    merged into the launcher intent by the FCM SDK.
    private fun handleOpenCall(intent: Intent) {
        var callId = intent.getLongExtra(MyFirebaseMessagingService.EXTRA_CALL_ID, 0L)
        var channel = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_CHANNEL) ?: ""
        var callType = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_CALL_TYPE) ?: "voice"
        var peerId = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_PEER_ID) ?: ""
        var peerName = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_PEER_NAME) ?: ""
        var peerAvatar = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_PEER_AVATAR) ?: ""

        if (callId <= 0 || channel.isBlank()) {
            if (intent.getStringExtra("type") == "call_incoming") {
                callId = intent.getStringExtra("call_id")?.toLongOrNull() ?: 0L
                channel = intent.getStringExtra("channel") ?: ""
                callType = intent.getStringExtra("call_type") ?: "voice"
                peerId = intent.getStringExtra("actor_id") ?: intent.getStringExtra("peer_id") ?: ""
                peerName = intent.getStringExtra("actor_name") ?: ""
                peerAvatar = intent.getStringExtra("actor_avatar") ?: ""
            }
        }
        if (callId <= 0 || channel.isBlank()) return

        CallSessionManager.startIncoming(
            CallSessionManager.Session(
                callId = callId,
                channel = channel,
                callType = callType,
                peerId = peerId,
                peerName = peerName,
                peerAvatar = peerAvatar,
                peerInitial = peerName.firstOrNull()?.toString() ?: "?",
                autoAccept = intent.getBooleanExtra(MyFirebaseMessagingService.EXTRA_AUTO_ACCEPT, false)
            )
        )
    }

    // FCM deep-links: follow->profile, reel/product->detail, chat/message/call->chat.
    // Call types handled by handleOpenCall above (full call UI); here only routing.
    private fun handleNotificationDeepLink(intent: Intent) {
        val action = intent.action ?: ""
        val notifType = intent.getStringExtra("notif_type") ?: ""
        try {
            when {
                action == "OPEN_FOLLOW" || notifType == "follow" -> {
                    val uid = intent.getStringExtra(com.example.data.push.MyFirebaseMessagingService.EXTRA_PEER_ID) ?: ""
                    if (uid.isNotBlank()) com.example.data.push.DeepLinkManager.post(
                        com.example.data.push.DeepLinkManager.Target.Follow(uid)
                    )
                }
                action == "OPEN_REEL" || notifType == "reel" -> {
                    val rid = intent.getStringExtra("reel_id") ?: ""
                    if (rid.isNotBlank()) com.example.data.push.DeepLinkManager.post(
                        com.example.data.push.DeepLinkManager.Target.Reel(rid)
                    )
                }
                action == "OPEN_PRODUCT" || notifType == "product" -> {
                    val pid = intent.getStringExtra("product_id") ?: ""
                    if (pid.isNotBlank()) com.example.data.push.DeepLinkManager.post(
                        com.example.data.push.DeepLinkManager.Target.Product(pid)
                    )
                }
                action == "OPEN_CHAT" || notifType == "chat" || notifType == "message" -> {
                    val cid = intent.getStringExtra("conversation_id") ?: ""
                    if (cid.isNotBlank()) com.example.data.push.DeepLinkManager.post(
                        com.example.data.push.DeepLinkManager.Target.Chat(cid)
                    )
                }
            }
        } catch (_: Exception) {}
    }

    private fun handlePayPalDeepLink(intent: Intent?, authViewModel: AuthViewModel?, shopViewModel: ShopViewModel?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        val host = uri.host ?: return
        val path = uri.path ?: return

        // P0 FIX: PayPal returns `token=EC-...` (order id) and optionally `PayerID`.
        // Previous code read only `orderId` → real return URLs with `?token=` were ignored
        // and capture never ran. Accept all three spellings.
        val orderId = uri.getQueryParameter("orderId")
            ?: uri.getQueryParameter("order_id")
            ?: uri.getQueryParameter("token") ?: ""

        when {
            host == "payment" && path.contains("success") -> {
                // Validate before capture: an empty/deep-link-spoofed orderId
                // must never trigger a capture call.
                if (orderId.isNotBlank()) shopViewModel?.deepLinkCapturePayPal(orderId)
            }
            host == "ghassanstore.ma" && path.contains("payment/success") -> {
                if (orderId.isNotBlank()) shopViewModel?.deepLinkCapturePayPal(orderId)
            }
            host == "api.ghassanstore.ma" && path.contains("payment/success") -> {
                if (orderId.isNotBlank()) shopViewModel?.deepLinkCapturePayPal(orderId)
            }
            // Payment cancelled in the browser: nothing to capture. The
            // Subscription screen observes status on resume; just consume the
            // intent so it is not re-handled.
            host == "payment" && path.contains("cancel") -> {
                android.util.Log.i("PayPal", "payment cancelled by user")
            }
            (host == "ghassanstore.ma" || host == "api.ghassanstore.ma") && path.contains("payment/cancel") -> {
                android.util.Log.i("PayPal", "payment cancelled by user")
            }
        }
    }
}