package com.example.domain.usecase.ai

import com.example.domain.model.ai.SmartNotification
import com.example.domain.repository.ai.INotificationIntelligenceRepository
import javax.inject.Inject

class GenerateSmartNotificationUseCase @Inject constructor(
    private val repository: INotificationIntelligenceRepository
) {
    suspend operator fun invoke(merchantId: String): Result<List<SmartNotification>> =
        repository.generateNotifications(merchantId)

    fun observe(merchantId: String) = repository.observeNotifications(merchantId)

    suspend fun markRead(notificationId: String) =
        repository.markAsRead(notificationId)

    suspend fun dismiss(notificationId: String) =
        repository.dismissNotification(notificationId)

    suspend fun getUnreadCount(merchantId: String): Int =
        repository.getUnreadCount(merchantId)
}
