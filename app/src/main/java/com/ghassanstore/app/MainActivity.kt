package com.ghassanstore.app
import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ghassanstore.app.core.security.SecureStorage
import com.ghassanstore.app.data.push.MyFirebaseMessagingService
import com.ghassanstore.app.data.push.PushRegistrar
import com.ghassanstore.app.data.websocket.ChatInboxPersister
import com.ghassanstore.app.data.websocket.ChatWebSocketClient
import com.ghassanstore.app.ui.navigation.AppNavigation
import com.ghassanstore.app.ui.theme.MyApplicationTheme
import com.ghassanstore.app.ui.viewmodel.AuthViewModel
import com.ghassanstore.app.ui.viewmodel.ShopViewModel
import androidx.lifecycle.lifecycleScope
import com.google.firebase.messaging.FirebaseMessaging
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Named
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.ghassanstore.app.core.common.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.edit
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var secureStorage: SecureStorage
    @Inject
    @Named("ws_client")
    lateinit var wsClient: okhttp3.OkHttpClient
    @Inject
    lateinit var chatInboxPersister: ChatInboxPersister
    @Inject
    lateinit var chatWsClient: ChatWebSocketClient
    @Inject
    @ApplicationScope
    lateinit var appScope: CoroutineScope
    private var callIntentState = mutableStateOf<Intent?>(null)
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        chatInboxPersister.start()
        MyFirebaseMessagingService.ensureChannels(this)
        if (savedInstanceState == null) {
            callIntentState.value = intent
        }
        setContent {
            val authViewModel: AuthViewModel = hiltViewModel()
            val shopViewModel: ShopViewModel = hiltViewModel()
            val currentUser by authViewModel.currentUser.collectAsStateWithLifecycle()
            LaunchedEffect(currentUser?.id) {
                try {
                    val user = currentUser
                    if (user != null) {
                        chatWsClient.connectDefault()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                            !notifPermissionPrompted()
                        ) {
                            markNotifPermissionPrompted()
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        try {
                            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                                if (task.isSuccessful) {
                                    task.result?.let { token ->
                                        lifecycleScope.launch(Dispatchers.IO) {
                                            try {
                                                PushRegistrar.registerPushToken(token)
                                            } catch (ce: CancellationException) {
                                                throw ce
                                            } catch (e: Exception) {
                                                android.util.Log.w("MainActivity", "push token registration failed", e)
                                            }
                                        }
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            android.util.Log.w("MainActivity", "FCM token unavailable", e)
                        }
                        shopViewModel.onSessionChanged(user.id)
                    } else {
                        shopViewModel.onSessionEnded()
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    android.util.Log.e("MainActivity", "session effect failed", e)
                }
            }
            LaunchedEffect(callIntentState.value) {
                callIntentState.value?.let { callIntent ->
                    try {
                        if (!intentAlreadyConsumed(callIntent)) {
                            handleNotificationDeepLink(callIntent)
                            handlePayPalDeepLink(callIntent, shopViewModel)
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        android.util.Log.e("MainActivity", "intent handling failed", e)
                    }
                    callIntentState.value = null
                    setIntent(Intent())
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
    override fun onStart() {
        super.onStart()
        com.ghassanstore.app.data.websocket.AppForeground.isForeground = true
        chatWsClient.onAppForeground()
    }
    override fun onStop() {
        super.onStop()
        com.ghassanstore.app.data.websocket.AppForeground.isForeground = false
        chatWsClient.onAppBackground()
    }
    private fun notifPermissionPrompted(): Boolean =
        try { secureStorage.uiPrefs.getBoolean(KEY_NOTIFICATION_PERMISSION_PROMPTED, false) } catch (_: Exception) { false }

    private fun markNotifPermissionPrompted() {
        try { secureStorage.uiPrefs.edit { putBoolean(KEY_NOTIFICATION_PERMISSION_PROMPTED, true) } } catch (_: Exception) {}
    }

    private fun handleNotificationDeepLink(intent: Intent) {
        val action = intent.action ?: ""
        val notifType = intent.getStringExtra("notif_type")
            ?: intent.getStringExtra("type") ?: ""
        try {
            when {
                action == "OPEN_CALL" || notifType == "call" || notifType == "call_incoming" -> {
                    val callId = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_CALL_ID)
                        ?: intent.getStringExtra("call_id") ?: ""
                    if (callId.isNotBlank()) {
                        val peerName = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_PEER_NAME)
                            ?: intent.getStringExtra("actor_name") ?: "User"
                        com.ghassanstore.app.data.websocket.CallSession.setIncoming(
                            com.ghassanstore.app.data.websocket.CallSession.Incoming(
                                callId = callId,
                                peerId = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_PEER_ID)
                                    ?: intent.getStringExtra("actor_id") ?: "",
                                peerName = peerName,
                                peerInitial = peerName.firstOrNull()?.toString() ?: "?",
                                isVideo = (intent.getStringExtra(MyFirebaseMessagingService.EXTRA_CALL_TYPE)
                                    ?: intent.getStringExtra("call_type") ?: "")
                                    .equals("video", ignoreCase = true),
                                channel = intent.getStringExtra(MyFirebaseMessagingService.EXTRA_CHANNEL)
                                    ?: intent.getStringExtra("channel") ?: ""
                            )
                        )
                    }
                }
                action == "OPEN_FOLLOW" || notifType == "follow" -> {
                    val uid = intent.getStringExtra(com.ghassanstore.app.data.push.MyFirebaseMessagingService.EXTRA_PEER_ID)
                        ?: intent.getStringExtra("actor_id") ?: ""
                    if (uid.isNotBlank()) com.ghassanstore.app.data.push.DeepLinkManager.post(
                        com.ghassanstore.app.data.push.DeepLinkManager.Target.Follow(uid)
                    )
                }
                action == "OPEN_REEL" || notifType == "reel" ||
                    notifType == "comment" || notifType == "like" -> {
                    val rid = intent.getStringExtra("reel_id") ?: ""
                    if (rid.isNotBlank()) com.ghassanstore.app.data.push.DeepLinkManager.post(
                        com.ghassanstore.app.data.push.DeepLinkManager.Target.Reel(rid)
                    )
                }
                action == "OPEN_PRODUCT" || notifType == "product" -> {
                    val pid = intent.getStringExtra("product_id") ?: ""
                    if (pid.isNotBlank()) com.ghassanstore.app.data.push.DeepLinkManager.post(
                        com.ghassanstore.app.data.push.DeepLinkManager.Target.Product(pid)
                    )
                }
                action == "OPEN_CHAT" || notifType == "chat" || notifType == "message" ||
                    notifType == "new_message" -> {
                    val cid = intent.getStringExtra("conversation_id") ?: ""
                    if (cid.isNotBlank()) com.ghassanstore.app.data.push.DeepLinkManager.post(
                        com.ghassanstore.app.data.push.DeepLinkManager.Target.Chat(cid)
                    )
                }
                action == "OPEN_ORDERS" || notifType == "order" -> {
                    com.ghassanstore.app.data.push.DeepLinkManager.post(
                        com.ghassanstore.app.data.push.DeepLinkManager.Target.Orders
                    )
                }
            }
        } catch (_: Exception) {}
    }
    private fun handlePayPalDeepLink(intent: Intent?, shopViewModel: ShopViewModel?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        val host = uri.host ?: return
        val path = uri.path ?: return
        val orderId = uri.getQueryParameter("orderId")
            ?: uri.getQueryParameter("order_id")
            ?: uri.getQueryParameter("token") ?: ""
        val pendingOrderId = try {
            secureStorage.getString(com.ghassanstore.app.core.security.StorageKeys.PENDING_PAYPAL_ORDER_ID)
        } catch (_: Exception) { null }
        val trustedOrderId = orderId.takeIf {
            it.isNotBlank() && !pendingOrderId.isNullOrBlank() && it == pendingOrderId
        }
        if (orderId.isNotBlank() && trustedOrderId == null) {
            android.util.Log.w("PayPal", "ignoring deep link with unverified order id")
        }
        when {
            uri.scheme == "ghassanstore" && host == "payment" && path.contains("success") -> {
                if (trustedOrderId != null) shopViewModel?.deepLinkCapturePayPal(trustedOrderId)
            }
            host == "ghassanstore.ma" && path.contains("payment/success") -> {
                if (trustedOrderId != null) shopViewModel?.deepLinkCapturePayPal(trustedOrderId)
            }
            host == "api.ghassanstore.ma" && path.contains("payment/success") -> {
                if (trustedOrderId != null) shopViewModel?.deepLinkCapturePayPal(trustedOrderId)
            }
            uri.scheme == "ghassanstore" && host == "payment" && path.contains("cancel") -> {
                android.util.Log.i("PayPal", "payment cancelled by user")
            }
            (host == "ghassanstore.ma" || host == "api.ghassanstore.ma") && path.contains("payment/cancel") -> {
                android.util.Log.i("PayPal", "payment cancelled by user")
            }
            uri.scheme == "ghassanstore" && host == "reel" -> {
                val rid = uri.lastPathSegment ?: ""
                if (rid.isNotBlank()) com.ghassanstore.app.data.push.DeepLinkManager.post(
                    com.ghassanstore.app.data.push.DeepLinkManager.Target.Reel(rid)
                )
            }
            uri.scheme == "ghassanstore" && host == "product" -> {
                val pid = uri.lastPathSegment ?: ""
                if (pid.isNotBlank()) com.ghassanstore.app.data.push.DeepLinkManager.post(
                    com.ghassanstore.app.data.push.DeepLinkManager.Target.Product(pid)
                )
            }
            (host == "ghassanstore.ma" || host == "api.ghassanstore.ma") && path.startsWith("/reel/") -> {
                val rid = path.removePrefix("/reel/").trim('/').substringBefore('/')
                if (rid.isNotBlank()) com.ghassanstore.app.data.push.DeepLinkManager.post(
                    com.ghassanstore.app.data.push.DeepLinkManager.Target.Reel(rid)
                )
            }
            (host == "ghassanstore.ma" || host == "api.ghassanstore.ma") && path.startsWith("/product/") -> {
                val pid = path.removePrefix("/product/").trim('/').substringBefore('/')
                if (pid.isNotBlank()) com.ghassanstore.app.data.push.DeepLinkManager.post(
                    com.ghassanstore.app.data.push.DeepLinkManager.Target.Product(pid)
                )
            }
        }
    }
    @Suppress("DEPRECATION")
    private fun intentFingerprint(intent: Intent): String {
        val sb = StringBuilder()
        sb.append(intent.action).append('|').append(intent.dataString).append('|')
        val extras = intent.extras
        if (extras != null) {
            extras.keySet().sorted().forEach { k ->
                sb.append(k).append('=').append(extras.get(k)?.toString()).append(';')
            }
        }
        return sb.toString()
    }
    private fun intentAlreadyConsumed(intent: Intent): Boolean {
        val fingerprint = intentFingerprint(intent)
        val seen = try {
            secureStorage.uiPrefs.getStringSet(KEY_CONSUMED_INTENT_FINGERPRINT, emptySet())
                ?.toMutableSet() ?: mutableSetOf()
        } catch (_: Exception) { mutableSetOf() }
        if (seen.contains(fingerprint)) return true
        seen.add(fingerprint)
        while (seen.size > 16) {
            seen.remove(seen.first())
        }
        try {
            secureStorage.uiPrefs.edit {
                putStringSet(KEY_CONSUMED_INTENT_FINGERPRINT, seen)
            }
        } catch (_: Exception) {}
        return false
    }
    companion object {
        private const val KEY_NOTIFICATION_PERMISSION_PROMPTED = "notif_permission_prompted"
        private const val KEY_CONSUMED_INTENT_FINGERPRINT = "consumed_intent_fingerprint"
    }
}
