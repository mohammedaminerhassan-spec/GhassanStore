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
import com.example.MainActivity
import com.example.R
import com.example.data.calls.CallRepository
import com.example.data.calls.CallSessionManager
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

// ─────────────────────────────────────────────────────────────────────────
// Handles FCM messages:
//  - "call_incoming" data → pushes the call into CallSessionManager and shows
//    a WhatsApp-style call notification: caller name + avatar, ringtone,
//    full-screen intent and Accept (رد) / Decline (رفض) action buttons.
//  - "follow" data → WhatsApp-style notification when someone follows you
//    (also shown when the app is closed, like real WhatsApp).
//  - onNewToken → re-registers the device token with the backend.
// ─────────────────────────────────────────────────────────────────────────
class MyFirebaseMessagingService : FirebaseMessagingService() {

    // P1.76 FIX: bounded lifecycle scope (not global) — cancelled in onDestroy, use goAsync for FCM
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        const val CHANNEL_CALLS = "calls"
        const val CHANNEL_FOLLOWS = "follows"
        const val EXTRA_CALL_ID = "call_id"
        const val EXTRA_CHANNEL = "channel"
        const val EXTRA_CALL_TYPE = "call_type"
        const val EXTRA_PEER_ID = "peer_id"
        const val EXTRA_PEER_NAME = "peer_name"
        const val EXTRA_PEER_AVATAR = "peer_avatar"
        const val EXTRA_AUTO_ACCEPT = "auto_accept"
        const val ACTION_DECLINE = "com.example.action.DECLINE_CALL"

        /** Creates the call/follow channels once, so the system-displayed FCM
         *  notification (app killed/background) rings & vibrates properly. */
        fun ensureChannels(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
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
            }
        }
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        // P0 FIX FCM retry: persist token string so SyncWorker can flush when VALIDATED.
        try {
            applicationContext.getSharedPreferences("ghassanstore_fcm", android.content.Context.MODE_PRIVATE)
                .edit().putString(com.example.core.security.StorageKeys.PENDING_FCM_TOKEN, token).apply()
        } catch (_: Exception) {}
        serviceScope.launch {
            try { CallRepository.registerPushToken(token) } catch (_: Exception) {}
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val data = message.data
        when (data["type"]) {
            "call_incoming" -> handleCall(data)
            "follow" -> handleFollow(data)
        }
    }

    // ── Follow notification (someone started following you) ──────────────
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
            .setSmallIcon(R.drawable.ic_launcher_foreground)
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
            serviceScope.launch {
                val avatar = fetchAvatar(actorAvatar)
                // Update the SAME notification id (no second buzz): silent update.
                if (avatar != null) {
                    builder.setLargeIcon(avatar)
                    builder.setOnlyAlertOnce(true)
                    manager.notify(actorId.hashCode() and 0x7FFFFFFF, builder.build())
                }
            }
            // Post immediately with the letter tile, then silently enrich above.
            // (Single audible post — the avatar fetch only updates in place.)
        }

        manager.notify(actorId.hashCode() and 0x7FFFFFFF, builder.build())
    }

    // ── Incoming call ────────────────────────────────────────────────────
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
        CallSessionManager.startIncoming(session)
        showCallNotification(callId, channel, callType, peerId, peerName, peerAvatar)

        if (peerAvatar.isNotBlank()) {
            serviceScope.launch {
                val avatar = fetchAvatar(peerAvatar)
                if (avatar != null) {
                    // Silent avatar enrichment of the SAME notification id:
                    // no second ring/vibration/full-screen.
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
        // Foreground apps already render the in-app incoming-call overlay from
        // CallSessionManager: skip the disruptive full-screen launch and post a
        // heads-up notification instead.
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
        // Notification IDs / PendingIntent request codes are 32-bit. Server call
        // ids are 64-bit (BIGSERIAL): mask to a stable non-negative Int so the
        // post/cancel/accept/decline quartet always addresses the same row.
        val notifId = (callId and 0x7FFFFFFFL).toInt()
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
            .setSmallIcon(R.drawable.ic_launcher_foreground)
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
        // Silent update path (avatar enrichment): same id, no second alert.
        if (onlyAlertOnce) builder.setOnlyAlertOnce(true)
        // Ring at most 60s: an unanswered call must not ring forever.
        // setTimeoutAfter exists on API 26+; minSdk is 24 so guard it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setTimeoutAfter(60_000L)
        }

        if (avatar != null) {
            builder.setLargeIcon(avatar)
        } else if (peerAvatar.isBlank()) {
            builder.setLargeIcon(letterBitmap(peerName.firstOrNull()?.toString()?.uppercase() ?: "?"))
        }

        manager.notify(notifId, builder.build())
    }

    private suspend fun fetchAvatar(url: String): Bitmap? = withContext(Dispatchers.IO) {
        // P0 fix: OOM guard + disconnect + downsample 50MB avatar -> 128x128
        if (url.isBlank() || url.length > 2048) return@withContext null
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.doInput = true
            conn.instanceFollowRedirects = true
            // cap content-length to 1MB to avoid OOM
            val len = conn.contentLength
            if (len > 1_048_576) return@withContext null
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.use { input ->
                    // downsample: decode bounds first, then sample to ~256px
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    // need to buffer because InputStream can't be reused
                    val bytes = input.readBytes()
                    if (bytes.size > 1_048_576) return@withContext null
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                    val maxDim = maxOf(opts.outWidth, opts.outHeight)
                    var sample = 1
                    while (maxDim / sample > 256) sample *= 2
                    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
                }
            } else null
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