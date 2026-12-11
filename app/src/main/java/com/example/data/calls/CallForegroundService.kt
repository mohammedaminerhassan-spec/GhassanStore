package com.example.data.calls
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.ui.theme.*
class CallForegroundService : Service() {
    private val CHANNEL_ID = "ghassanstore_call"
    private val CHANNEL_NAME = "Call Active"
    private val NOTIF_ID = 1001
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A null intent means the system restarted the service after the
        // process died. There is no call to attach it to, so do not keep an
        // "ongoing call" notification alive forever.
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH)
            channel.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            manager.createNotificationChannel(channel)
        }
        val isVideo = intent.getBooleanExtra(EXTRA_IS_VIDEO, false)
        val activityIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pi = PendingIntent.getActivity(
            this, 0, activityIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("جاري المكالمة")
            .setContentText("المكالمة نشطة في الخلفية")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pi)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .build()
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (isVideo && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        // startForeground throws SecurityException when the matching
        // while-in-use permission (microphone/camera) was not granted. Retrying
        // the exact same call in the catch used to turn that into a crash; a
        // failed retry now just stops the service instead.
        val started = try {
            ServiceCompat.startForeground(this, NOTIF_ID, notif, type)
            true
        } catch (e: Exception) {
            try {
                ServiceCompat.startForeground(this, NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                true
            } catch (e2: Exception) {
                false
            }
        }
        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }
        // The call session owner stops the service explicitly; a restart after
        // process death would leave a phantom ongoing notification.
        return START_NOT_STICKY
    }
    override fun onBind(intent: Intent?): android.os.IBinder? = null
}
private const val EXTRA_IS_VIDEO = "ghassanstore_call_is_video"
fun startCallForegroundService(context: Context, isVideo: Boolean = false) {
    // H-3: on API 31+ starting a foreground service from the background
    // throws ForegroundServiceStartNotAllowedException (process crash if
    // uncaught). This service is only for an *ongoing* call whose screen
    // already owns the session, so require the app to be foreground; the
    // incoming-call wakeup path (FCM/full-screen intent) does not use it.
    if (!AppForeground.isForeground) {
        android.util.Log.w("CallForegroundService", "startForegroundService skipped: app in background")
        return
    }
    try {
        ContextCompat.startForegroundService(
            context,
            Intent(context, CallForegroundService::class.java).putExtra(EXTRA_IS_VIDEO, isVideo)
        )
    } catch (e: Exception) {
        // SecurityException (missing while-in-use permission) or
        // IllegalStateException (race with backgrounding): the call itself
        // continues without the FGS notification; never crash the callUI.
        android.util.Log.w("CallForegroundService", "startForegroundService failed: ${e.message}")
    }
}
fun stopCallForegroundService(context: Context) {
    context.stopService(Intent(context, CallForegroundService::class.java))
}
