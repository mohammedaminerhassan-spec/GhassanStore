package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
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

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Call signaling + FCM token registration on app start.
        CallSignaling.init(secureStorage)
        CallSignaling.start()
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (task.isSuccessful) {
                task.result?.let { token ->
                    CoroutineScope(Dispatchers.IO).launch {
                        CallRepository.registerPushToken(token)
                    }
                }
            }
        }

        callIntentState.value = intent
        if (intent.action == "OPEN_CALL") {
            handleOpenCall(intent)
        }

        setContent {
            val authViewModel: AuthViewModel = hiltViewModel()

            val shopViewModel: ShopViewModel = hiltViewModel()

            LaunchedEffect(intent) {
                handlePayPalDeepLink(intent, authViewModel, shopViewModel)
            }
            LaunchedEffect(callIntentState.value) {
                callIntentState.value?.let { callIntent ->
                    if (callIntent.action == "OPEN_CALL") {
                        handleOpenCall(callIntent)
                        callIntentState.value = null
                    }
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
        if (intent.action == "OPEN_CALL") {
            callIntentState.value = intent
        }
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
    private fun handleOpenCall(intent: Intent) {
        val callId = intent.getLongExtra(MyFirebaseMessagingService.EXTRA_CALL_ID, 0L)
        val channel = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_CHANNEL) ?: ""
        val callType = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_CALL_TYPE) ?: "voice"
        val peerId = intent.getLongExtra(MyFirebaseMessagingService.EXTRA_PEER_ID, 0L)
        val peerName = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_PEER_NAME) ?: ""
        val peerAvatar = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_PEER_AVATAR) ?: ""
        val autoAccept = intent.getBooleanExtra(MyFirebaseMessagingService.EXTRA_AUTO_ACCEPT, false)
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
                autoAccept = autoAccept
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