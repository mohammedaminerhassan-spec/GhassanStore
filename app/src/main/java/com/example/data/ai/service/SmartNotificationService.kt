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
import com.example.data.ai.remote.AiApiClient
import com.example.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.atomic.AtomicInteger

class SmartNotificationService(context: Context) {

    private val appContext = context.applicationContext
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

        val pendingIntent = PendingIntent.getActivity(
            appContext,
            notificationIdCounter.incrementAndGet(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(appContext, channelId)
            .setContentTitle(notification.title)
            .setContentText(notification.message)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(notification.message)
            )

        notificationManager.notify(notificationIdCounter.incrementAndGet(), builder.build())
    }

    fun markAsRead(notificationId: String) {
        scope.launch {
            try {
                AiApiClient.service.markNotificationRead(notificationId)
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
