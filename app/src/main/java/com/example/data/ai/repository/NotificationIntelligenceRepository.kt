package com.example.data.ai.repository
import com.example.data.ai.local.AiCacheDao
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ProductEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
class NotificationIntelligenceRepositoryImpl(
    private val cacheDao: AiCacheDao,
    private val productAnalysisRepo: AiProductAnalysisRepositoryImpl,
    private val aiApiService: AiApiService,
    private val localProductsProvider: suspend () -> List<ProductEntity>
) : com.example.domain.repository.ai.INotificationIntelligenceRepository {
    private val _notifications = MutableStateFlow<List<com.example.domain.model.ai.SmartNotification>>(emptyList())
    override suspend fun generateNotifications(merchantId: String): Result<List<com.example.domain.model.ai.SmartNotification>> {
        return try {
            val remote = aiApiService.getNotifications(merchantId)
            if (remote.isSuccessful) {
                val envelope = remote.body() ?: return Result.success(generateLocalNotifications(merchantId))
                val list = envelope.notifications.map { dto ->
                    com.example.domain.model.ai.SmartNotification(
                        id = dto.id, recipientId = dto.recipient_id,
                        type = com.example.domain.model.ai.NotificationType.values().firstOrNull { it.name == dto.type } ?: com.example.domain.model.ai.NotificationType.PRODUCT_NEEDS_BETTER_PHOTOS,
                        priority = com.example.domain.model.ai.NotificationPriority.values().firstOrNull { it.name == dto.priority } ?: com.example.domain.model.ai.NotificationPriority.NORMAL,
                        title = dto.title, message = dto.displayMessage,
                        actionLabel = dto.action_label, actionRoute = dto.action_route,
                        metadata = dto.metadata, generatedAt = dto.eventAt,
                        source = com.example.domain.model.ai.NotificationSource.AI_ANALYSIS
                    )
                }
                _notifications.value = list
                Result.success(list)
            } else if (remote.code() == 401 || remote.code() == 429 || remote.code() >= 500) {
                // No fake success on auth/rate-limit/server errors (see
                // RecommendationRepositoryImpl); offline still falls back.
                Result.failure(Exception("notifications_http_${remote.code()}"))
            } else {
                Result.success(generateLocalNotifications(merchantId))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.success(generateLocalNotifications(merchantId))
        }
    }
    override fun observeNotifications(merchantId: String) = _notifications.asStateFlow()
    override suspend fun markAsRead(notificationId: String) {
        _notifications.value = _notifications.value.map { if (it.id == notificationId) it.copy(isRead = true) else it }
        try { aiApiService.markNotificationRead(notificationId) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
    }
    override suspend fun dismissNotification(notificationId: String) {
        _notifications.value = _notifications.value.map { if (it.id == notificationId) it.copy(isDismissed = true) else it }
        try { aiApiService.deleteNotification(notificationId) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
    }
    override suspend fun clearAll(merchantId: String) { _notifications.value = emptyList() }
    override suspend fun getUnreadCount(merchantId: String): Int =
        _notifications.value.count { !it.isRead && !it.isDismissed }
    override suspend fun scheduleWeeklyReport(merchantId: String) {
        persistReportSchedule(merchantId, "weekly")
    }
    override suspend fun scheduleMonthlyReport(merchantId: String) {
        persistReportSchedule(merchantId, "monthly")
    }
    private suspend fun persistReportSchedule(merchantId: String, kind: String) {
        try {
            val now = System.currentTimeMillis()
            val windowMs = if (kind == "weekly") 7 * 24 * 60 * 60 * 1000L else 30L * 24 * 60 * 60 * 1000
            cacheDao.insertOrReplace(
                com.example.data.ai.local.AiCacheEntity(
                    cacheKey = "report_schedule_${kind}_$merchantId",
                    cacheType = com.example.data.ai.local.AiCacheType.ANALYTICS_REPORT,
                    jsonPayload = "{\"kind\":\"$kind\",\"scheduled_at\":$now}",
                    expiresAt = now + windowMs
                )
            )
            cacheDao.pruneExpired()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {}
    }
    private suspend fun generateLocalNotifications(merchantId: String): List<com.example.domain.model.ai.SmartNotification> {
        val products = localProductsProvider().filter { it.merchantId == merchantId }
        val notifications = mutableListOf<com.example.domain.model.ai.SmartNotification>()
        var id = 1
        products.forEach { product ->
            if (product.logoUri.isBlank()) {
                val (title, msg) = com.example.domain.model.ai.NotificationTemplateBuilder.buildProductNeedsBetterPhotos(product.title)
                notifications.add(com.example.domain.model.ai.SmartNotification(
                    id = "notif_${id++}", recipientId = merchantId,
                    type = com.example.domain.model.ai.NotificationType.PRODUCT_NEEDS_BETTER_PHOTOS,
                    priority = com.example.domain.model.ai.NotificationPriority.HIGH,
                    title = title, message = msg,
                    actionLabel = "تحديث الصور", actionRoute = "dashboard",
                    metadata = mapOf("productId" to product.id),
                    source = com.example.domain.model.ai.NotificationSource.AI_ANALYSIS
                ))
            }
            if (product.quantity in 1..5) {
                val (title, msg) = com.example.domain.model.ai.NotificationTemplateBuilder.buildLowStock(product.title, product.quantity)
                notifications.add(com.example.domain.model.ai.SmartNotification(
                    id = "notif_${id++}", recipientId = merchantId,
                    type = com.example.domain.model.ai.NotificationType.LOW_STOCK_WARNING,
                    priority = com.example.domain.model.ai.NotificationPriority.HIGH,
                    title = title, message = msg,
                    actionLabel = "تجديد المخزون", actionRoute = "dashboard",
                    metadata = mapOf("productId" to product.id, "qty" to product.quantity.toString()),
                    source = com.example.domain.model.ai.NotificationSource.SYSTEM
                ))
            }
        }
        return notifications.take(20)
    }
}
