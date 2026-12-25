package com.ghassanstore.app.data.websocket

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ghassanstore.app.R
import com.ghassanstore.app.data.push.MyFirebaseMessagingService

/**
 * Keeps the process (and therefore the WebView call + signaling socket)
 * alive while a call screen is open, even if the user switches apps.
 */
class CallForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val isVideo = intent?.getBooleanExtra(EXTRA_VIDEO, false) ?: false
        MyFirebaseMessagingService.ensureChannels(this)
        val notification = NotificationCompat.Builder(this, MyFirebaseMessagingService.CHANNEL_CALLS)
            .setContentTitle("مكالمة جارية")
            .setContentText(if (isVideo) "مكالمة فيديو" else "مكالمة صوتية")
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val types = if (isVideo) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIF_ID, notification, types)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val EXTRA_VIDEO = "call_video"
        private const val NOTIF_ID = 7411

        fun start(context: Context, isVideo: Boolean) {
            val intent = Intent(context, CallForegroundService::class.java)
                .putExtra(EXTRA_VIDEO, isVideo)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CallForegroundService::class.java))
        }
    }
}
