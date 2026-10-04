package com.example.domain.usecase

import com.example.core.domain.Result
import com.example.domain.repository.NotificationRepositoryInterface
import com.example.data.ai.dto.NotificationDto
import javax.inject.Inject

class GetNotificationsUseCase @Inject constructor(
    private val repository: NotificationRepositoryInterface
) {
    suspend operator fun invoke(): Result<List<NotificationDto>> = repository.getNotifications()
}

class MarkNotificationAsReadUseCase @Inject constructor(
    private val repository: NotificationRepositoryInterface
) {
    suspend operator fun invoke(notificationId: String): Result<Unit> = repository.markAsRead(notificationId)
}

class MarkAllNotificationsAsReadUseCase @Inject constructor(
    private val repository: NotificationRepositoryInterface
) {
    suspend operator fun invoke(): Result<Unit> = repository.markAllAsRead()
}

class DeleteNotificationUseCase @Inject constructor(
    private val repository: NotificationRepositoryInterface
) {
    suspend operator fun invoke(notificationId: String): Result<Unit> = repository.deleteNotification(notificationId)
}
