package com.example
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
import com.example.core.security.SecureStorage
import com.example.data.calls.CallRepository
import com.example.data.calls.CallSessionManager
import com.example.data.calls.CallSignaling
import com.example.data.push.MyFirebaseMessagingService
import com.example.data.websocket.ChatInboxPersister
import com.example.data.websocket.ChatWebSocketClient
import com.example.ui.navigation.AppNavigation
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ShopViewModel
import androidx.lifecycle.lifecycleScope
import com.google.firebase.messaging.FirebaseMessaging
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Named
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.example.core.common.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
        // F-09: result intentionally unused — splash exit timing is governed
        // by the Compose splash + session gate in AppNavigation.
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        CallSignaling.init(secureStorage, wsClient, appScope)
        // Collects WS events for the whole process lifetime so an incoming
        // message is stored in Room even when no chat screen is open.
        chatInboxPersister.start()
        MyFirebaseMessagingService.ensureChannels(this)
        // F-06: on process-death restore Android redelivers the ORIGINAL
        // intent with a non-null savedInstanceState. Handling it again
        // replays stale call/deep-link/PayPal intents; setIntent() alone
        // (in-memory) does not survive process death. Fresh cold starts
        // (savedInstanceState == null) and onNewIntent still handle intents;
        // the persisted fingerprint check in the effect dedupes the rest.
        if (savedInstanceState == null) {
            callIntentState.value = intent
        }
        setContent {
            val authViewModel: AuthViewModel = hiltViewModel()
            val shopViewModel: ShopViewModel = hiltViewModel()
            val currentUser by authViewModel.currentUser.collectAsStateWithLifecycle()
            // Keyed on the user ID, not the whole entity: a profile update
            // produces a new MerchantEntity and must not re-prompt for the
            // notification permission or re-register the FCM token.
            LaunchedEffect(currentUser?.id) {
                // F-05: never let a startup side-effect (socket connect, FCM
                // token fetch, permission prompt) crash the process via the
                // composition effect. Cancellation always propagates.
                try {
                    val user = currentUser
                    if (user != null) {
                        CallSignaling.start()
                        // App-scope socket ownership: chat + call signaling stay
                        // alive for the process, not only while ChatViewModel
                        // happens to exist (P1-13).
                        chatWsClient.connectDefault()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                            !notifPermissionPrompted()
                        ) {
                            markNotifPermissionPrompted()
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        // F-04: FirebaseMessaging.getInstance() throws
                        // IllegalStateException when FirebaseApp failed to
                        // initialize; guard it so a broken Firebase install
                        // cannot exit the process at launch for signed-in
                        // users. Session sync below must still run.
                        try {
                            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                                if (task.isSuccessful) {
                                    task.result?.let { token ->
                                        lifecycleScope.launch(Dispatchers.IO) {
                                            try {
                                                CallRepository.registerPushToken(token)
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
                        CallSignaling.stop()
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    android.util.Log.e("MainActivity", "session effect failed", e)
                    try {
                        com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(e)
                    } catch (_: Throwable) {}
                }
            }
            LaunchedEffect(callIntentState.value) {
                callIntentState.value?.let { callIntent ->
                    try {
                        // F-06: persisted fingerprint dedupe (survives process
                        // death, unlike setIntent) on top of the
                        // savedInstanceState gate in onCreate.
                        if (!intentAlreadyConsumed(callIntent)) {
                            handleOpenCall(callIntent)
                            handleNotificationDeepLink(callIntent)
                            handlePayPalDeepLink(callIntent, authViewModel, shopViewModel)
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        android.util.Log.e("MainActivity", "intent handling failed", e)
                        try {
                            com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(e)
                        } catch (_: Throwable) {}
                    }
                    callIntentState.value = null
                    // Consume the activity intent: recreation (rotation /
                    // process restore) re-reads getIntent() in onCreate and
                    // used to replay the same deep link / PayPal capture.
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
        com.example.data.calls.AppForeground.isForeground = true
        chatWsClient.onAppForeground()
    }
    override fun onStop() {
        super.onStop()
        com.example.data.calls.AppForeground.isForeground = false
        chatWsClient.onAppBackground()
    }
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
        // Intent extras are untrusted (exported activity): any on-device app
        // could forge them. Auto-accept is therefore honored ONLY when the
        // FCM accept tap set EXTRA_AUTO_ACCEPT *and* a ringing session for
        // this exact call already exists (created in-process from the
        // authenticated FCM payload) — a bare forged intent can never
        // create an auto-accepted session, but the real accept tap now
        // upgrades the ringing session instead of doing nothing.
        val acceptTapped = intent.getBooleanExtra(MyFirebaseMessagingService.EXTRA_AUTO_ACCEPT, false)
        val existing = CallSessionManager.session.value
        // F-07: never create a call session from extras alone. Sessions are
        // created only by the authenticated FCM/WS path in-process
        // (CallSignaling.handleJsonEvent / MyFirebaseMessagingService); a
        // tap intent may only upgrade that matching ringing session.
        if (existing == null || existing.callId != callId) {
            android.util.Log.w("MainActivity", "ignoring call intent without matching in-process ringing session")
            return
        }
        val honorAutoAccept = acceptTapped &&
            CallSessionManager.state.value == CallSessionManager.State.RINGING
        CallSessionManager.startIncoming(
            CallSessionManager.Session(
                callId = callId,
                channel = channel,
                callType = callType,
                peerId = peerId,
                peerName = peerName,
                peerAvatar = peerAvatar,
                peerInitial = peerName.firstOrNull()?.toString() ?: "?",
                autoAccept = honorAutoAccept
            )
        )
        // Only send the user to Android settings when a call is actually
        // ringing and permission is still missing (once, never on app launch).
        promptForFullScreenIntentIfNeeded()
    }
    /**
     * On Android 14+ (API 34) USE_FULL_SCREEN_INTENT is no longer granted by
     * default for apps targeting SDK 34+. Without it setFullScreenIntent() is
     * silently dropped and an incoming call only produces a heads-up
     * notification instead of the ringing call screen. Ask only when a call is
     * really incoming, and only once — never on a normal app launch.
     */
    private fun notifPermissionPrompted(): Boolean =
        try { secureStorage.uiPrefs.getBoolean(KEY_NOTIFICATION_PERMISSION_PROMPTED, false) } catch (_: Exception) { false }

    private fun markNotifPermissionPrompted() {
        try { secureStorage.uiPrefs.edit().putBoolean(KEY_NOTIFICATION_PERMISSION_PROMPTED, true).apply() } catch (_: Exception) {}
    }

    private fun promptForFullScreenIntentIfNeeded() {
        if (Build.VERSION.SDK_INT < 34) return
        val prefs = try { secureStorage.uiPrefs } catch (_: Exception) { return }
        if (prefs.getBoolean(KEY_FULL_SCREEN_INTENT_PROMPTED, false)) return
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.canUseFullScreenIntent()) return
            prefs.edit().putBoolean(KEY_FULL_SCREEN_INTENT_PROMPTED, true).apply()
            val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                data = Uri.fromParts("package", packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (_: Throwable) { }
        }
    }

    private fun handleNotificationDeepLink(intent: Intent) {
        val action = intent.action ?: ""
        // Background FCM taps deliver the server data payload directly as
        // extras (key "type"); notifications posted locally by
        // MyFirebaseMessagingService use "notif_type".
        val notifType = intent.getStringExtra("notif_type")
            ?: intent.getStringExtra("type") ?: ""
        try {
            when {
                action == "OPEN_FOLLOW" || notifType == "follow" -> {
                    val uid = intent.getStringExtra(com.example.data.push.MyFirebaseMessagingService.EXTRA_PEER_ID)
                        ?: intent.getStringExtra("actor_id") ?: ""
                    if (uid.isNotBlank()) com.example.data.push.DeepLinkManager.post(
                        com.example.data.push.DeepLinkManager.Target.Follow(uid)
                    )
                }
                action == "OPEN_REEL" || notifType == "reel" ||
                    notifType == "comment" || notifType == "like" -> {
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
                action == "OPEN_CHAT" || notifType == "chat" || notifType == "message" ||
                    notifType == "new_message" -> {
                    val cid = intent.getStringExtra("conversation_id") ?: ""
                    if (cid.isNotBlank()) com.example.data.push.DeepLinkManager.post(
                        com.example.data.push.DeepLinkManager.Target.Chat(cid)
                    )
                }
                action == "OPEN_ORDERS" || notifType == "order" -> {
                    com.example.data.push.DeepLinkManager.post(
                        com.example.data.push.DeepLinkManager.Target.Orders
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
        val orderId = uri.getQueryParameter("orderId")
            ?: uri.getQueryParameter("order_id")
            ?: uri.getQueryParameter("token") ?: ""
        // The activity is exported and the custom scheme cannot be verified, so
        // an attacker can inject any order id. Only capture the order this app
        // actually created and persisted.
        val pendingOrderId = try {
            secureStorage.getString(com.example.core.security.StorageKeys.PENDING_PAYPAL_ORDER_ID)
        } catch (_: Exception) { null }
        val trustedOrderId = orderId.takeIf {
            it.isNotBlank() && !pendingOrderId.isNullOrBlank() && it == pendingOrderId
        }
        if (orderId.isNotBlank() && trustedOrderId == null) {
            android.util.Log.w("PayPal", "ignoring deep link with unverified order id")
        }
        when {
            host == "payment" && path.contains("success") -> {
                if (trustedOrderId != null) shopViewModel?.deepLinkCapturePayPal(trustedOrderId)
            }
            host == "ghassanstore.ma" && path.contains("payment/success") -> {
                if (trustedOrderId != null) shopViewModel?.deepLinkCapturePayPal(trustedOrderId)
            }
            host == "api.ghassanstore.ma" && path.contains("payment/success") -> {
                if (trustedOrderId != null) shopViewModel?.deepLinkCapturePayPal(trustedOrderId)
            }
            host == "payment" && path.contains("cancel") -> {
                android.util.Log.i("PayPal", "payment cancelled by user")
            }
            (host == "ghassanstore.ma" || host == "api.ghassanstore.ma") && path.contains("payment/cancel") -> {
                android.util.Log.i("PayPal", "payment cancelled by user")
            }
            uri.scheme == "ghassanstore" && host == "reel" -> {
                val rid = uri.lastPathSegment ?: ""
                if (rid.isNotBlank()) com.example.data.push.DeepLinkManager.post(
                    com.example.data.push.DeepLinkManager.Target.Reel(rid)
                )
            }
            uri.scheme == "ghassanstore" && host == "product" -> {
                val pid = uri.lastPathSegment ?: ""
                if (pid.isNotBlank()) com.example.data.push.DeepLinkManager.post(
                    com.example.data.push.DeepLinkManager.Target.Product(pid)
                )
            }
            (host == "ghassanstore.ma" || host == "api.ghassanstore.ma") && path.startsWith("/reel/") -> {
                val rid = path.removePrefix("/reel/").trim('/').substringBefore('/')
                if (rid.isNotBlank()) com.example.data.push.DeepLinkManager.post(
                    com.example.data.push.DeepLinkManager.Target.Reel(rid)
                )
            }
            (host == "ghassanstore.ma" || host == "api.ghassanstore.ma") && path.startsWith("/product/") -> {
                val pid = path.removePrefix("/product/").trim('/').substringBefore('/')
                if (pid.isNotBlank()) com.example.data.push.DeepLinkManager.post(
                    com.example.data.push.DeepLinkManager.Target.Product(pid)
                )
            }
        }
    }
    // F-06: persisted last-consumed intent fingerprint. Survives process
    // death (unlike setIntent), so a redelivered original intent after
    // restore is recognized and skipped even if the savedInstanceState
    // gate is bypassed (e.g. task relaunch paths).
    @Suppress("DEPRECATION") // Bundle.get(String) fingerprinting: typed getters would miss non-String extras.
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
        val stored = try {
            secureStorage.uiPrefs.getString(KEY_CONSUMED_INTENT_FINGERPRINT, null)
        } catch (_: Exception) { null }
        if (stored == fingerprint) return true
        try {
            secureStorage.uiPrefs.edit()
                .putString(KEY_CONSUMED_INTENT_FINGERPRINT, fingerprint)
                .commit()
        } catch (_: Exception) {}
        return false
    }
    companion object {
        private const val KEY_FULL_SCREEN_INTENT_PROMPTED = "full_screen_intent_prompted"
        private const val KEY_NOTIFICATION_PERMISSION_PROMPTED = "notif_permission_prompted"
        private const val KEY_CONSUMED_INTENT_FINGERPRINT = "consumed_intent_fingerprint"
    }
}
