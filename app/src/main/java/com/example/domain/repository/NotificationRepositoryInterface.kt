package com.example.domain.repository

import com.example.core.domain.Result
import com.example.data.ai.dto.NotificationDto

interface NotificationRepositoryInterface {
    suspend fun getNotifications(): Result<List<NotificationDto>>
    suspend fun markAsRead(id: String): Result<Unit>
    suspend fun markAllAsRead(): Result<Unit>
    suspend fun deleteNotification(id: String): Result<Unit>
}
