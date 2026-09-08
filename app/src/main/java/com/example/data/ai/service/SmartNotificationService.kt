package com.example.data.ai.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.data.ai.dto.NotificationDto
import com.example.data.ai.remote.AiApiService
import com.example.MainActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SmartNotificationService @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val aiApiService: AiApiService
) {
    private val channelId = "ghassanstore_notifications"
    private val notificationManager = NotificationManagerCompat.from(appContext)
    private val notificationIdCounter = AtomicInteger(1000)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Ghassanstore Notifications",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Smart notifications for your store"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 250, 250, 250)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            }
            val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    fun showSmartNotification(notification: NotificationDto) {
        showNotification(notification)
    }

    fun showNotification(notification: NotificationDto) {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("notification_id", notification.id)
        }

        val notificationId = notificationIdCounter.incrementAndGet()
        val pendingIntent = PendingIntent.getActivity(
            appContext,
            notificationId,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Root-cause fix: NotificationCompat.Builder without setSmallIcon throws
        // IllegalArgumentException on API 26+ ("Invalid notification (no valid
        // small icon)") and crashes the app on the first smart notification.
        val builder = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(notification.title)
            .setContentText(notification.displayMessage)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(notification.displayMessage)
            )

        // Android 13+: posting without POST_NOTIFICATIONS throws SecurityException.
        if (android.os.Build.VERSION.SDK_INT < 33 ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                appContext, android.Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notificationManager.notify(notificationId, builder.build())
        } else {
            Timber.w("Smart notification suppressed: POST_NOTIFICATIONS not granted")
        }
    }

    fun markAsRead(notificationId: String) {
        scope.launch {
            try {
                aiApiService.markNotificationRead(notificationId)
            } catch (e: Exception) {
                Timber.e(e, "Failed to mark notification as read")
            }
        }
    }

    fun clearAllNotifications() {
        notificationManager.cancelAll()
    }

    fun destroy() {
        scope.cancel()
    }
}
