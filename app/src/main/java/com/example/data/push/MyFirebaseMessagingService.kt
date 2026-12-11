package com.example.data.push
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.BuildConfig
import com.example.MainActivity
import com.example.R
import com.example.data.calls.CallRepository
import com.example.data.calls.CallSessionManager
import com.example.core.security.SecureStorage
import com.example.core.security.StorageKeys
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
@AndroidEntryPoint
class MyFirebaseMessagingService : FirebaseMessagingService() {
    // The Hilt singleton (was: a fresh SecureStorage per onNewToken call —
    // separate secureBroken/memFallback state, so a Keystore hiccup there
    // silently lost the pending token while the app's own instance worked).
    @Inject lateinit var secureStorage: SecureStorage
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** M-16: persist every push to local_notifications (owner-scoped, capped by trim). */
    private fun persistPushNotification(data: Map<String, String>, title: String, body: String, type: String) {
        val serverId = data["notification_id"] ?: data["id"] ?: data["message_id"]
        serviceScope.launch {
            try {
                val owner = try { secureStorage.getString(SecureStorage.KEY_USER_ID, null).orEmpty() } catch (_: Exception) { "" }
                val dao = com.example.data.database.ShopDatabase.getDatabase(applicationContext).shopDao()
                dao.insertNotification(
                    com.example.data.database.NotificationEntity(
                        id = serverId?.takeIf { it.isNotBlank() }
                            ?: "push_" + java.util.UUID.randomUUID().toString(),
                        title = title,
                        body = body,
                        type = type.uppercase(),
                        metadataJson = org.json.JSONObject(data as Map<*, *>).toString(),
                        createdAt = System.currentTimeMillis(),
                        ownerId = owner
                    )
                )
            } catch (_: Exception) {}
        }
    }
    private fun pushKey(data: Map<String, String>, fallback: String): String =
        (data["notification_id"] ?: data["id"] ?: data["message_id"] ?: fallback)
    companion object {
        const val CHANNEL_CALLS = "calls"
        const val CHANNEL_FOLLOWS = "follows"
        const val CHANNEL_MESSAGES = "messages"
        const val CHANNEL_SOCIAL = "social"
        const val EXTRA_CALL_ID = "call_id"
        const val EXTRA_CHANNEL = "channel"
        const val EXTRA_CALL_TYPE = "call_type"
        const val EXTRA_PEER_ID = "peer_id"
        const val EXTRA_PEER_NAME = "peer_name"
        const val EXTRA_PEER_AVATAR = "peer_avatar"
        const val EXTRA_AUTO_ACCEPT = "auto_accept"
        const val ACTION_DECLINE = "com.example.action.DECLINE_CALL"
        fun callTag(callId: Long): String = "call_$callId"
        // Avatar URLs arrive in a push payload, so they are untrusted input.
        // Production only ever serves avatars from these first-party hosts.
        private val RELEASE_AVATAR_HOSTS = setOf(
            "ghassanstore.ma", "api.ghassanstore.ma", "cdn.ghassanstore.ma"
        )
        private fun isAllowedReleaseAvatarHost(host: String): Boolean =
            host in RELEASE_AVATAR_HOSTS || host.endsWith(".ghassanstore.ma")
        private fun isLocalDebugHttpHost(host: String): Boolean {
            if (host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2") return true
            // Real private IPv4 literal only: a prefix check accepted
            // 192.168.evil.com as a local host.
            val octets = host.split('.')
            if (octets.size != 4) return false
            val nums = octets.map { it.toIntOrNull() }
            if (!nums.all { it != null && it in 0..255 }) return false
            val a = nums[0]!!
            val b = nums[1]!!
            return a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
        }
        fun ensureChannels(context: Context) {
            // F-10: getSystemService can return null (service disabled);
            // an unchecked cast here would crash MainActivity.onCreate.
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_CALLS,
                        "Calls",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), null)
                        enableVibration(true)
                        vibrationPattern = longArrayOf(0, 600, 500, 600, 500, 600)
                        setShowBadge(false)
                    }
                )
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_FOLLOWS,
                        "المتابعات / Follows",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), null)
                        enableVibration(true)
                        vibrationPattern = longArrayOf(0, 250, 180, 250)
                        setShowBadge(true)
                    }
                )
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_MESSAGES,
                        "الرسائل / Messages",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), null)
                        enableVibration(true)
                        vibrationPattern = longArrayOf(0, 250, 180, 250)
                        setShowBadge(true)
                    }
                )
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_SOCIAL,
                        "التفاعلات / Social",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), null)
                        enableVibration(true)
                        vibrationPattern = longArrayOf(0, 250, 180, 250)
                        setShowBadge(true)
                    }
                )
            }
        }
    }
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        try {
            secureStorage.putString(StorageKeys.PENDING_FCM_TOKEN, token)
            // Keep the currently registered token so logout can unregister this
            // device server-side instead of leaving it subscribed to push.
            secureStorage.putString(StorageKeys.ACTIVE_FCM_TOKEN, token)
        } catch (_: Exception) {}
        serviceScope.launch {
            // M-22: clear PENDING on success here too (SyncWorker previously
            // re-registered the same token every 15 min until it ran).
            val ok = try { CallRepository.registerPushToken(token) } catch (_: Exception) { false }
            if (ok) {
                try { secureStorage.remove(StorageKeys.PENDING_FCM_TOKEN) } catch (_: Exception) {}
            }
        }
    }
    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }
    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        // G-22: never notify for a logged-out/previous account. Gate on the
        // volatile memory token first (no Keystore IPC on the FCM thread);
        // a storage *exception* fails OPEN for call_incoming only (a lost
        // call must never depend on Keystore health), closed for everything.
        val pushType = (message.data["type"] ?: "").lowercase()
        val memoryToken = com.example.core.security.TokenStore.getToken()
        val gate: Boolean = when {
            !memoryToken.isNullOrBlank() -> true
            else -> try {
                !secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN, null).isNullOrBlank()
            } catch (_: Exception) {
                pushType == "call_incoming"
            }
        }
        if (!gate) {
            android.util.Log.w("FCM", "Dropped push: no active session token")
            return
        }
        // A push can arrive before the user ever opened the app: the channels
        // used to be created only by MainActivity, so those notifications
        // were silently dropped.
        try { ensureChannels(this) } catch (_: Exception) {}
        val data = message.data
        when ((data["type"] ?: "").lowercase()) {
            "call_incoming" -> handleCall(data)
            "follow" -> handleFollow(data)
            "comment", "like" -> handleSocial(data)
            "message", "new_message", "chat" -> handleChatMessage(data)
            "product", "new_product", "reel", "new_reel" -> handleContent(data)
            "order" -> handleOrder(data)
            else -> android.util.Log.w("FCM", "Dropped unknown push type=${data["type"]}")
        }
    }
    private fun handleFollow(data: Map<String, String>) {
        val actorName = data["actor_name"] ?: data["title"] ?: return
        val actorId = data["actor_id"] ?: ""
        val actorAvatar = data["actor_avatar"] ?: ""
        val isFollowingBack = data["is_following_back"]?.toBooleanStrictOrNull() == true
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_FOLLOWS,
                    "المتابعات / Follows",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), null)
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 250, 180, 250)
                    setShowBadge(true)
                }
            )
        }
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("notif_type", "follow")
            putExtra(EXTRA_PEER_ID, actorId)
            putExtra(EXTRA_PEER_NAME, actorName)
            putExtra(EXTRA_PEER_AVATAR, actorAvatar)
            action = "OPEN_FOLLOW"
        }
        val openPending = PendingIntent.getActivity(
            this, actorId.hashCode() and 0x7FFFFFFF, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val body = if (isFollowingBack) {
            "بدأ بمتابعتك الآن · تابعوه أيضًا / is now following you"
        } else {
            "بدأ بمتابعتك الآن / is now following you"
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_FOLLOWS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(actorName)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .setGroup("follows")
            .setGroupSummary(false)
        if (actorAvatar.isNotBlank()) {
            builder.setLargeIcon(letterBitmap(actorName.firstOrNull()?.toString()?.uppercase() ?: "?"))
        }
        persistPushNotification(data, actorName, body, "follow")
        manager.notify(pushKey(data, actorId).hashCode() and 0x7FFFFFFF, builder.build())
        if (actorAvatar.isNotBlank()) {
            serviceScope.launch {
                val avatar = fetchAvatar(actorAvatar)
                if (avatar != null) {
                    builder.setLargeIcon(avatar)
                    builder.setOnlyAlertOnce(true)
                    manager.notify(pushKey(data, actorId).hashCode() and 0x7FFFFFFF, builder.build())
                }
            }
        }
    }
    private fun handleSocial(data: Map<String, String>) {
        val type = (data["type"] ?: "social").lowercase()
        val title = data["title"] ?: data["actor_name"] ?: "Ghassanstore"
        val body = data["body"] ?: data["text"] ?: "تفاعل جديد"
        val reelId = data["reel_id"] ?: data["reelId"] ?: ""
        val actorId = data["actor_id"] ?: ""
        val actorName = data["actor_name"] ?: title
        val actorAvatar = data["actor_avatar"] ?: ""
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("notif_type", "reel")
            putExtra("reel_id", reelId)
            putExtra(EXTRA_PEER_ID, actorId)
            putExtra(EXTRA_PEER_NAME, actorName)
            putExtra(EXTRA_PEER_AVATAR, actorAvatar)
            action = "OPEN_REEL"
        }
        val pending = PendingIntent.getActivity(
            this, (reelId + type).hashCode() and 0x7FFFFFFF, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_SOCIAL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("$actorName: $title")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setGroup("social")
        persistPushNotification(data, "$actorName: $title", body, type)
        manager.notify(pushKey(data, reelId + type + actorId).hashCode() and 0x7FFFFFFF, builder.build())
    }
    private fun handleChatMessage(data: Map<String, String>) {
        // G-22: while foregrounded the WS/sync path persists the message;
        // a tray duplicate for the open app is pure noise.
        if (com.example.data.calls.AppForeground.isForeground) return
        val senderName = data["actor_name"] ?: data["sender_name"] ?: data["title"] ?: "رسالة جديدة"
        val text = data["body"] ?: data["text"] ?: "📎 مرفق"
        val convId = data["conversation_id"] ?: data["conversationId"] ?: ""
        val senderId = data["actor_id"] ?: data["sender_id"] ?: ""
        val avatar = data["actor_avatar"] ?: ""
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("notif_type", "chat")
            putExtra("conversation_id", convId)
            putExtra(EXTRA_PEER_ID, senderId)
            putExtra(EXTRA_PEER_NAME, senderName)
            putExtra(EXTRA_PEER_AVATAR, avatar)
            action = "OPEN_CHAT"
        }
        val pending = PendingIntent.getActivity(
            this, (convId + senderId).hashCode() and 0x7FFFFFFF, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(senderName)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setGroup("messages")
            .setOnlyAlertOnce(false)
        persistPushNotification(data, senderName, text, "message")
        manager.notify(pushKey(data, convId.ifBlank { senderId }).hashCode() and 0x7FFFFFFF, builder.build())
    }
    private fun handleContent(data: Map<String, String>) {
        val type = (data["type"] ?: "").lowercase()
        val merchantName = data["actor_name"] ?: data["merchant_name"] ?: data["title"] ?: "متجر"
        val title = data["title"] ?: "جديد من $merchantName"
        val body = data["body"] ?: data["text"] ?: title
        val productId = data["product_id"] ?: data["productId"] ?: ""
        val reelId = data["reel_id"] ?: data["reelId"] ?: ""
        val isReel = type.contains("reel") || (reelId.isNotBlank() && productId.isBlank())
        val targetId = if (isReel) reelId else productId
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (isReel) {
                putExtra("notif_type", "reel")
                putExtra("reel_id", targetId)
                action = "OPEN_REEL"
            } else {
                putExtra("notif_type", "product")
                putExtra("product_id", targetId)
                action = "OPEN_PRODUCT"
            }
            putExtra(EXTRA_PEER_NAME, merchantName)
        }
        val pending = PendingIntent.getActivity(
            this, (targetId + type).hashCode() and 0x7FFFFFFF, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_SOCIAL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("$merchantName نشر ${if (isReel) "ريلز" else "منتجاً"}")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .setContentIntent(pending)
        // Stable id per (type,target): repeat pushes for the same product/
        // reel update one notification instead of stacking new ones.
        persistPushNotification(data, "$merchantName نشر ${if (isReel) "ريلز" else "منتجاً"}", body, type)
        manager.notify(pushKey(data, type + ":" + targetId).hashCode() and 0x7FFFFFFF, builder.build())
    }
    private fun handleOrder(data: Map<String, String>) {
        val title = data["title"] ?: "تحديث الطلب"
        val body = data["body"] ?: data["text"] ?: ""
        val orderId = data["order_id"] ?: data["orderId"] ?: ""
        val status = data["status"] ?: ""
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("notif_type", "order")
            putExtra("order_id", orderId)
            putExtra("status", status)
            action = "OPEN_ORDERS"
        }
        val notifKey = "order" + orderId + status
        val pending = PendingIntent.getActivity(
            this, notifKey.hashCode() and 0x7FFFFFFF, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_SOCIAL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setGroup("orders")
        persistPushNotification(data, title, body, "order")
        manager.notify(pushKey(data, notifKey).hashCode() and 0x7FFFFFFF, builder.build())
    }
    private fun handleCall(data: Map<String, String>) {
        val callId = data["call_id"]?.toLongOrNull() ?: 0L
        val channel = data["channel"] ?: ""
        val callType = data["call_type"] ?: "voice"
        val peerName = data["actor_name"] ?: ""
        val peerId = data["actor_id"] ?: data["peer_id"] ?: ""
        val peerAvatar = data["actor_avatar"] ?: ""
        if (callId <= 0 || channel.isBlank()) return
        val session = CallSessionManager.Session(
            callId = callId,
            channel = channel,
            callType = callType,
            peerId = peerId,
            peerName = peerName,
            peerAvatar = peerAvatar,
            peerInitial = peerName.firstOrNull()?.toString() ?: "?"
        )
        if (!CallSessionManager.startIncoming(session)) {
            // Busy: do not ring or offer Accept for a call that cannot start.
            return
        }
        showCallNotification(callId, channel, callType, peerId, peerName, peerAvatar)
        if (peerAvatar.isNotBlank()) {
            serviceScope.launch {
                val avatar = fetchAvatar(peerAvatar)
                if (avatar != null) {
                    showCallNotification(
                        callId, channel, callType, peerId, peerName, peerAvatar,
                        avatar = avatar, onlyAlertOnce = true
                    )
                }
            }
        }
    }
    private fun showCallNotification(
        callId: Long, channel: String, callType: String,
        peerId: String, peerName: String, peerAvatar: String,
        avatar: Bitmap? = null,
        onlyAlertOnce: Boolean = false
    ) {
        val launchFullScreen = !com.example.data.calls.AppForeground.isForeground
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channelObj = NotificationChannel(
                CHANNEL_CALLS,
                "Calls",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), null)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 600, 500, 600, 500, 600)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channelObj)
        }
        val callLabel = if (callType == "video") "مكالمة فيديو / Video call" else "مكالمة صوتية / Voice call"
        val acceptIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_CHANNEL, channel)
            putExtra(EXTRA_CALL_TYPE, callType)
            putExtra(EXTRA_PEER_ID, peerId)
            putExtra(EXTRA_PEER_NAME, peerName)
            putExtra(EXTRA_PEER_AVATAR, peerAvatar)
            putExtra(EXTRA_AUTO_ACCEPT, true)
            action = "OPEN_CALL"
        }
        val notifId = (callId and 0x7FFFFFFFL).toInt()
        val notifTag = "call_$callId"
        val acceptPending = PendingIntent.getActivity(
            this, notifId, acceptIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val declineIntent = Intent(this, CallActionReceiver::class.java).apply {
            action = ACTION_DECLINE
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_PEER_NAME, peerName)
        }
        val declinePending = PendingIntent.getBroadcast(
            this, notifId, declineIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(peerName.ifBlank { "Caller" })
            .setContentText(callLabel)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(false)
            .setOngoing(true)
            .setContentIntent(acceptPending)
            .setFullScreenIntent(acceptPending, launchFullScreen)
            .addAction(NotificationCompat.Action(R.drawable.ic_call_end_white, "رفض / Decline", declinePending))
            .addAction(NotificationCompat.Action(R.drawable.ic_call_white, "رد / Accept", acceptPending))
        if (onlyAlertOnce) builder.setOnlyAlertOnce(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setTimeoutAfter(60_000L)
        }
        if (avatar != null) {
            builder.setLargeIcon(avatar)
        } else if (peerAvatar.isBlank()) {
            builder.setLargeIcon(letterBitmap(peerName.firstOrNull()?.toString()?.uppercase() ?: "?"))
        }
        manager.notify(notifTag, 0, builder.build())
    }
    private suspend fun fetchAvatar(url: String): Bitmap? = withContext(Dispatchers.IO) {
        if (url.isBlank() || url.length > 2048) return@withContext null
        // Parse the URL instead of trusting a string prefix: an attacker can
        // otherwise smuggle a scheme/host past a naive startsWith() check.
        val parsed = try { java.net.URI(url) } catch (_: Exception) { return@withContext null }
        val scheme = parsed.scheme?.lowercase()
        val host = parsed.host?.lowercase()
        if (scheme.isNullOrBlank() || host.isNullOrBlank()) return@withContext null
        val isHttps = scheme == "https"
        val isHttp = scheme == "http"
        if (!isHttps && !isHttp) return@withContext null
        if (BuildConfig.DEBUG) {
            // Debug: https is unrestricted, http is only for local/dev servers.
            if (isHttp && !isLocalDebugHttpHost(host)) return@withContext null
        } else {
            // Release: https only, and only for the first-party avatar hosts.
            if (!isHttps || !isAllowedReleaseAvatarHost(host)) return@withContext null
        }
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.doInput = true
            conn.instanceFollowRedirects = true
            val len = conn.contentLength
            if (len > 1_048_576) return@withContext null
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return@withContext null
            // Re-check the FINAL URL: a first-party https URL may redirect to an
            // arbitrary host, which would bypass the allowlist above.
            val finalUrl = conn.url
            val finalScheme = finalUrl.protocol?.lowercase()
            val finalHost = finalUrl.host?.lowercase()
            if (finalScheme.isNullOrBlank() || finalHost.isNullOrBlank()) return@withContext null
            if (BuildConfig.DEBUG) {
                if (finalScheme != "https" && finalScheme != "http") return@withContext null
                if (finalScheme == "http" && !isLocalDebugHttpHost(finalHost)) return@withContext null
            } else {
                if (finalScheme != "https" || !isAllowedReleaseAvatarHost(finalHost)) return@withContext null
            }
            val tmp = java.io.File.createTempFile("avatar_", ".img", cacheDir)
            try {
                var total = 0L
                conn.inputStream.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > 1_048_576) return@withContext null
                            out.write(buf, 0, n)
                        }
                    }
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(tmp.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                if (bounds.outWidth > 2048 || bounds.outHeight > 2048) return@withContext null
                val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                var sample = 1
                while (maxDim / sample > 256) sample *= 2
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeFile(tmp.absolutePath, decodeOpts)
            } finally {
                try { tmp.delete() } catch (_: Exception) {}
            }
        } catch (_: Exception) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }
    private fun letterBitmap(letter: String): Bitmap {
        val size = 128
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(124, 58, 237))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 64f
            textAlign = Paint.Align.CENTER
        }
        val y = (size / 2f) - ((paint.descent() + paint.ascent()) / 2f)
        canvas.drawText(letter, size / 2f, y, paint)
        return bmp
    }
}
