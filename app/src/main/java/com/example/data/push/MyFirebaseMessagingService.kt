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
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
        scope.launch {
            CallRepository.registerPushToken(token)
        }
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
            scope.launch {
                val avatar = fetchAvatar(actorAvatar)
                if (avatar != null) {
                    builder.setLargeIcon(avatar)
                    manager.notify(actorId.hashCode() and 0x7FFFFFFF, builder.build())
                }
            }
        }

        manager.notify(actorId.hashCode() and 0x7FFFFFFF, builder.build())
    }

    // ── Incoming call ────────────────────────────────────────────────────
    private fun handleCall(data: Map<String, String>) {
        val callId = data["call_id"]?.toLongOrNull() ?: 0L
        val channel = data["channel"] ?: ""
        val callType = data["call_type"] ?: "voice"
        val peerName = data["actor_name"] ?: ""
        val peerId = data["actor_id"]?.toLongOrNull() ?: 0L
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
            scope.launch {
                val avatar = fetchAvatar(peerAvatar)
                if (avatar != null) {
                    showCallNotification(callId, channel, callType, peerId, peerName, peerAvatar, avatar)
                }
            }
        }
    }

    private fun showCallNotification(
        callId: Long, channel: String, callType: String,
        peerId: Long, peerName: String, peerAvatar: String,
        avatar: Bitmap? = null
    ) {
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
        val acceptPending = PendingIntent.getActivity(
            this, callId.toInt(), acceptIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val declineIntent = Intent(this, CallActionReceiver::class.java).apply {
            action = ACTION_DECLINE
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_PEER_NAME, peerName)
        }
        val declinePending = PendingIntent.getBroadcast(
            this, callId.toInt(), declineIntent,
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
            .setFullScreenIntent(acceptPending, true)
            .addAction(NotificationCompat.Action(R.drawable.ic_call_end_white, "رفض / Decline", declinePending))
            .addAction(NotificationCompat.Action(R.drawable.ic_call_white, "رد / Accept", acceptPending))

        if (avatar != null) {
            builder.setLargeIcon(avatar)
        } else if (peerAvatar.isBlank()) {
            builder.setLargeIcon(letterBitmap(peerName.firstOrNull()?.toString()?.uppercase() ?: "?"))
        }

        manager.notify(callId.toInt(), builder.build())
    }

    private suspend fun fetchAvatar(url: String): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.doInput = true
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.use { BitmapFactory.decodeStream(it) }
            } else {
                null
            }
        } catch (_: Exception) {
            null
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