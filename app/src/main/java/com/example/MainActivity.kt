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
import androidx.lifecycle.lifecycleScope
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
import com.google.firebase.messaging.FirebaseMessaging
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var secureStorage: SecureStorage

    private var callIntentState = mutableStateOf<Intent?>(null)
    private var viewIntentState = mutableStateOf<Intent?>(null)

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

        // Call signaling + FCM token registration on app start.
        CallSignaling.init(secureStorage)
        CallSignaling.start()
        MyFirebaseMessagingService.ensureChannels(this)
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (task.isSuccessful) {
                task.result?.let { token ->
                    lifecycleScope.launch(Dispatchers.IO) {
                        CallRepository.registerPushToken(token)
                    }
                }
            }
        }

        // Both handlers run exactly once per intent via composition effects below.
        callIntentState.value = intent
        viewIntentState.value = intent

        setContent {
            val authViewModel: AuthViewModel = hiltViewModel()

            val shopViewModel: ShopViewModel = hiltViewModel()

            LaunchedEffect(viewIntentState.value) {
                viewIntentState.value?.let { pending ->
                    handlePayPalDeepLink(pending, authViewModel, shopViewModel)
                    viewIntentState.value = null
                }
            }
            LaunchedEffect(callIntentState.value) {
                callIntentState.value?.let { callIntent ->
                    handleOpenCall(callIntent)
                    callIntentState.value = null
                }
            }

            val isDark by authViewModel.isDarkTheme.collectAsState()
            val lang by authViewModel.appLanguage.collectAsState()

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
        // State updates (not setIntent) are what trigger recomposition effects.
        callIntentState.value = intent
        viewIntentState.value = intent
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        com.example.data.auth.FacebookAuth.callbackManager.onActivityResult(requestCode, resultCode, data)
    }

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
        var peerId = intent.getLongExtra(MyFirebaseMessagingService.EXTRA_PEER_ID, 0L)
        var peerName = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_PEER_NAME) ?: ""
        var peerAvatar = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_PEER_AVATAR) ?: ""

        if (callId <= 0 || channel.isBlank()) {
            if (intent.getStringExtra("type") == "call_incoming") {
                callId = intent.getStringExtra("call_id")?.toLongOrNull() ?: 0L
                channel = intent.getStringExtra("channel") ?: ""
                callType = intent.getStringExtra("call_type") ?: "voice"
                peerId = intent.getStringExtra("actor_id")?.toLongOrNull() ?: 0L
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

    private fun handlePayPalDeepLink(intent: Intent?, authViewModel: AuthViewModel?, shopViewModel: ShopViewModel?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        val host = uri.host ?: return
        val path = uri.path ?: return

        val orderId = uri.getQueryParameter("orderId") ?: ""

        when {
            host == "payment" && path.contains("success") -> {
                shopViewModel?.deepLinkCapturePayPal(orderId)
            }
            host == "ghassanstore.ma" && path.contains("payment/success") -> {
                shopViewModel?.deepLinkCapturePayPal(orderId)
            }
            host == "api.ghassanstore.ma" && path.contains("payment/success") -> {
                shopViewModel?.deepLinkCapturePayPal(orderId)
            }
        }
    }
}