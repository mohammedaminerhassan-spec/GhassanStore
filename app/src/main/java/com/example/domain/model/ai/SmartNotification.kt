package com.example.domain.model.ai

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class SmartNotification(
    val id: String,
    val recipientId: String,
    val type: NotificationType,
    val priority: NotificationPriority,
    val title: String,
    val message: String,
    val actionLabel: String?,
    val actionRoute: String?,
    val metadata: Map<String, String>,
    val generatedAt: Long = System.currentTimeMillis(),
    val scheduledFor: Long? = null,
    val isRead: Boolean = false,
    val isDismissed: Boolean = false,
    val source: NotificationSource
)

enum class NotificationType {

    PRODUCT_NEEDS_BETTER_PHOTOS,
    PRODUCT_PRICE_TOO_HIGH,
    PRODUCT_PRICE_TOO_LOW,
    PRODUCT_DESCRIPTION_INCOMPLETE,
    PRODUCT_TITLE_NEEDS_IMPROVEMENT,
    PRODUCT_CATEGORY_MISMATCH,
    PRODUCT_IMAGE_BLURRY,
    PRODUCT_DUPLICATE_DETECTED,
    PRODUCT_FAKE_IMAGE_DETECTED,

    PRODUCT_IS_TRENDING,
    CATEGORY_DEMAND_INCREASED,
    COMPETITOR_PRICE_DROP,
    SEASONAL_OPPORTUNITY,
    TRENDING_KEYWORD_MATCH,

    LOW_STOCK_WARNING,
    OUT_OF_STOCK_ALERT,
    RESTOCK_REMINDER,

    WEEKLY_PERFORMANCE_SUMMARY,
    MONTHLY_AI_REPORT,
    DAILY_STATS_DIGEST,
    CTR_DROP_ALERT,
    VIEWS_SPIKE_DETECTED,

    ACCOUNT_TIER_UPGRADE_AVAILABLE,
    SPAM_WARNING,
    PRODUCT_REJECTED_REVIEW,
    PRODUCT_APPROVED,

    NEW_FOLLOWER,
    PRODUCT_FAVORITED,
    REEL_COMMENT
}

enum class NotificationPriority { LOW, NORMAL, HIGH, URGENT }

enum class NotificationSource {
    AI_ANALYSIS,
    ANALYTICS_ENGINE,
    RANKING_SYSTEM,
    MODERATION_SYSTEM,
    RECOMMENDATION_ENGINE,
    SYSTEM
}

data class NotificationTriggerConfig(
    val lowStockThreshold: Int = 5,
    val priceTooHighMultiplier: Float = 2.0f,
    val priceTooLowMultiplier: Float = 0.3f,
    val blurScoreThreshold: Float = 0.5f,
    val qualityScoreThreshold: Float = 40f,
    val weeklyReportDayOfWeek: Int = 1,
    val monthlyReportDayOfMonth: Int = 1
)

object NotificationTemplateBuilder {
    fun buildProductNeedsBetterPhotos(productTitle: String): Pair<String, String> {
        val title = "📸 صور المنتج تحتاج تحسيناً"
        val message = "منتج \"$productTitle\" يحتوي على صور ضبابية أو منخفضة الجودة. إضافة صور أوضح يزيد من معدل الظهور بنسبة 60٪."
        return Pair(title, message)
    }

    fun buildPriceTooHigh(productTitle: String, currentPrice: Double, marketValue: Double): Pair<String, String> {
        val title = "💰 السعر مرتفع جداً"
        val message = "سعر \"$productTitle\" (${currentPrice.toLong()} درهم) أعلى بكثير من القيمة السوقية (${marketValue.toLong()} درهم). فكر في تخفيض السعر لزيادة المبيعات."
        return Pair(title, message)
    }

    fun buildProductIsTrending(productTitle: String, categoryName: String): Pair<String, String> {
        val title = "🔥 منتجك يتصدر الترندينغ!"
        val message = "\"$productTitle\" في فئة \"$categoryName\" شعبيته ترتفع بسرعة. تأكد من توفر الكمية الكافية!"
        return Pair(title, message)
    }

    fun buildWeeklyReport(productsCount: Int, totalViews: Long, topCategory: String): Pair<String, String> {
        val title = "📊 تقريرك الأسبوعي جاهز"
        val message = "هذا الأسبوع: $productsCount منتج | $totalViews مشاهدة | أفضل فئة: $topCategory. اضغط لرؤية التقرير الكامل."
        return Pair(title, message)
    }

    fun buildLowStock(productTitle: String, remainingQty: Int): Pair<String, String> {
        val title = "⚠️ تحذير نفاد المخزون"
        val message = "تبقى فقط $remainingQty وحدة من \"$productTitle\". قم بتجديد المخزون الآن لتفادي فقدان مبيعات."
        return Pair(title, message)
    }
}
