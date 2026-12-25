package com.ghassanstore.app.domain.repository
import com.ghassanstore.app.core.domain.Result
import com.ghassanstore.app.data.ai.dto.NotificationDto
interface NotificationRepositoryInterface {
    suspend fun getNotifications(): Result<List<NotificationDto>>
    suspend fun markAsRead(id: String): Result<Unit>
    suspend fun markAllAsRead(): Result<Unit>
    suspend fun deleteNotification(id: String): Result<Unit>
}
