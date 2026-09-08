package com.example.domain.repository.ai

import com.example.domain.model.ai.SmartNotification
import com.example.domain.model.ai.NotificationType
import kotlinx.coroutines.flow.Flow

interface INotificationIntelligenceRepository {
    suspend fun generateNotifications(merchantId: String): Result<List<SmartNotification>>
    fun observeNotifications(merchantId: String): Flow<List<SmartNotification>>
    suspend fun markAsRead(notificationId: String)
    suspend fun dismissNotification(notificationId: String)
    suspend fun clearAll(merchantId: String)
    suspend fun getUnreadCount(merchantId: String): Int
    suspend fun scheduleWeeklyReport(merchantId: String)
    suspend fun scheduleMonthlyReport(merchantId: String)
}
