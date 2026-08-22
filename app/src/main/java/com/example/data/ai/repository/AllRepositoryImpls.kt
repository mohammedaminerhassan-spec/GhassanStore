package com.example.data.ai.repository

import android.util.Log
import com.example.core.security.SecureStorage
import com.example.data.ai.dto.RankedFeedRequestDto
import com.example.data.ai.local.AiCacheDao
import com.example.data.ai.remote.AiApiClient
import com.example.data.database.ProductEntity
import com.example.domain.model.ai.*
import com.example.domain.repository.ai.ISearchRankingRepository
import com.example.domain.repository.ai.RankingSignalUpdate
import com.example.domain.repository.ai.SignalType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

class SearchRankingRepositoryImpl @Inject constructor(
    private val cacheDao: AiCacheDao
) : ISearchRankingRepository {

    private val TAG = "SearchRankingRepo"
    private val _feed = MutableStateFlow<List<RankedProduct>>(emptyList())

    override suspend fun getRankedFeed(
        products: List<ProductEntity>,
        userProfile: UserInterestProfile?,
        section: FeedSection,
        page: Int,
        pageSize: Int
    ): Result<List<RankedProduct>> {
        return try {
            val backendResult = tryBackendRanking(products, userProfile, section, page, pageSize)
            if (backendResult != null) {
                _feed.value = backendResult
                Result.success(backendResult)
            } else {
                Result.failure(Exception("Backend unavailable"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getRankingScore(productId: String): RankingScore? = null

    override suspend fun updateRankingSignal(productId: String, signal: RankingSignalUpdate) {
        try {
            AiApiClient.service.sendRankingSignal(
                mapOf(
                    "product_id" to productId,
                    "signal_type" to signal.signalType.name,
                    "value" to signal.value,
                    "user_id" to (signal.userId ?: "")
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "Could not send signal: ${e.message}")
        }
    }

    override fun observeRankedFeed(userId: String?): Flow<List<RankedProduct>> = _feed.asStateFlow()

    override suspend fun invalidateRankingCache(productId: String) {
        cacheDao.deleteByKey("ranking_$productId")
    }

    private suspend fun tryBackendRanking(
        products: List<ProductEntity>,
        userProfile: UserInterestProfile?,
        section: FeedSection,
        page: Int,
        pageSize: Int
    ): List<RankedProduct>? {
        return try {
            val request = RankedFeedRequestDto(
                product_ids = products.map { it.id },
                user_id = userProfile?.userId,
                section = section.name,
                page = page,
                page_size = pageSize,
                user_interests = userProfile?.viewedCategories?.keys?.toList()
            )
            val response = AiApiClient.service.getRankedFeed(request)
            if (response.isSuccessful) {
                response.body()?.items?.map { dto ->
                    RankedProduct(
                        productId = dto.product_id,
                        rankPosition = dto.rank_position,
                        score = RankingScore(
                            productId = dto.product_id,
                            imageQualityScore = dto.image_quality_score,
                            titleQualityScore = 0.5f,
                            descriptionQualityScore = 0.5f,
                            ctrScore = dto.ctr_score,
                            favoritesScore = 0f,
                            sharesScore = 0f,
                            viewsScore = 0f,
                            engagementScore = dto.engagement_score,
                            conversionRateScore = 0f,
                            freshnessScore = dto.freshness_score,
                            sellerReputationScore = dto.seller_rep_score,
                            userAffinityScore = dto.user_affinity_score,
                            categoryPopularityScore = 0.5f,
                            spamScore = 0f,
                            reportCountPenalty = 0f,
                            negativeFeedbackPenalty = 0f,
                            finalScore = dto.final_score,
                            isPromoted = dto.is_promoted,
                            isFlagged = dto.is_flagged
                        ),
                        feedSection = FeedSection.values().firstOrNull { it.name == dto.feed_section } ?: section
                    )
                }
            } else null
        } catch (e: Exception) {
            Log.w(TAG, "Backend ranking unavailable: ${e.message}")
            null
        }
    }
}

// ── Remaining repository stubs (wired to backend or local fallback) ──────────

class MarketplaceAnalyticsRepositoryImpl(
    private val cacheDao: AiCacheDao
) : com.example.domain.repository.ai.IMarketplaceAnalyticsRepository {
    private val _report = MutableStateFlow<com.example.domain.model.ai.MarketplaceAnalyticsReport?>(null)

    override suspend fun getAnalyticsReport(type: ReportType): Result<com.example.domain.model.ai.MarketplaceAnalyticsReport> {
        return try {
            val response = AiApiClient.service.getAnalyticsReport(type.name)
            if (response.isSuccessful) {
                val dto = response.body() ?: return Result.success(generateOfflineReport(type))
                val report = mapDto(dto, type)
                _report.value = report
                Result.success(report)
            } else {
                Result.success(generateOfflineReport(type))
            }
        } catch (e: Exception) {
            Result.success(generateOfflineReport(type))
        }
    }

    override fun observeAnalytics() = _report.asStateFlow()

    override suspend fun recordProductView(productId: String, userId: String?) {
        try { AiApiClient.service.trackEvent(com.example.data.ai.dto.TrackEventRequestDto(
            event_type = "view", product_id = productId, user_id = userId,
            query = null, results_count = null, session_id = java.util.UUID.randomUUID().toString()
        )) } catch (_: Exception) {}
    }

    override suspend fun recordProductClick(productId: String, userId: String?) {
        try { AiApiClient.service.trackEvent(com.example.data.ai.dto.TrackEventRequestDto(
            event_type = "click", product_id = productId, user_id = userId,
            query = null, results_count = null, session_id = java.util.UUID.randomUUID().toString()
        )) } catch (_: Exception) {}
    }

    override suspend fun recordSearch(query: String, resultsCount: Int) {
        try { AiApiClient.service.trackEvent(com.example.data.ai.dto.TrackEventRequestDto(
            event_type = "search", product_id = null, user_id = null,
            query = query, results_count = resultsCount, session_id = java.util.UUID.randomUUID().toString()
        )) } catch (_: Exception) {}
    }

    override suspend fun recordFavorite(productId: String, userId: String?) {
        try { AiApiClient.service.trackEvent(com.example.data.ai.dto.TrackEventRequestDto(
            event_type = "favorite", product_id = productId, user_id = userId,
            query = null, results_count = null, session_id = java.util.UUID.randomUUID().toString()
        )) } catch (_: Exception) {}
    }

    override suspend fun invalidateCache() { cacheDao.deleteByType(com.example.data.ai.local.AiCacheType.ANALYTICS_REPORT) }

    private fun mapDto(dto: com.example.data.ai.dto.AnalyticsResponseDto, type: ReportType) =
        com.example.domain.model.ai.MarketplaceAnalyticsReport(
            reportType = type,
            totalProducts = dto.total_products,
            activeProducts = dto.active_products,
            inactiveProducts = dto.inactive_products,
            abandonedProducts = dto.abandoned_products,
            newProductsToday = 0, newProductsThisWeek = 0, newProductsThisMonth = 0,
            bestCategories = dto.best_categories.map { c ->
                com.example.domain.model.ai.CategoryInsight(c.name, c.product_count, c.total_views, c.conversion_rate, c.avg_product_score, Trend.RISING)
            },
            weakCategories = dto.weak_categories.map { c ->
                com.example.domain.model.ai.CategoryInsight(c.name, c.product_count, c.total_views, c.conversion_rate, c.avg_product_score, Trend.DECLINING)
            },
            trendingCategories = dto.best_categories.take(3).map { it.name },
            totalSellers = 0, activeSellers = 0,
            topSellers = emptyList(), lowPerformanceSellers = emptyList(),
            totalViews = dto.total_views, totalClicks = dto.total_clicks,
            totalFavorites = dto.total_favorites, totalShares = 0L,
            averageCtr = dto.avg_ctr, conversionRate = dto.conversion_rate,
            dailyGrowthRate = dto.daily_growth_rate,
            weeklyGrowthRate = dto.weekly_growth_rate,
            monthlyGrowthRate = dto.monthly_growth_rate,
            insights = dto.insights.map { i ->
                com.example.domain.model.ai.MarketInsight(InsightType.CATEGORY_OPPORTUNITY, i.title, i.description, InsightImpact.MEDIUM, i.action_required)
            },
            recommendations = emptyList(),
            healthScore = dto.health_score
        )

    private fun generateOfflineReport(type: ReportType) = com.example.domain.model.ai.MarketplaceAnalyticsReport(
        reportType = type, totalProducts = 0, activeProducts = 0, inactiveProducts = 0,
        abandonedProducts = 0, newProductsToday = 0, newProductsThisWeek = 0, newProductsThisMonth = 0,
        bestCategories = emptyList(), weakCategories = emptyList(), trendingCategories = emptyList(),
        totalSellers = 0, activeSellers = 0, topSellers = emptyList(), lowPerformanceSellers = emptyList(),
        totalViews = 0L, totalClicks = 0L, totalFavorites = 0L, totalShares = 0L,
        averageCtr = 0f, conversionRate = 0f, dailyGrowthRate = 0f,
        weeklyGrowthRate = 0f, monthlyGrowthRate = 0f,
        insights = emptyList(), recommendations = listOf("تحقق من اتصال الإنترنت لعرض التحليلات"),
        healthScore = 50f
    )
}

class RecommendationRepositoryImpl(
    private val cacheDao: AiCacheDao,
    private val localProductsProvider: suspend () -> List<ProductEntity>
) : com.example.domain.repository.ai.IRecommendationRepository {
    private val _feed = MutableStateFlow<com.example.domain.model.ai.RecommendationFeed?>(null)

    override suspend fun getRecommendations(
        userId: String?,
        userProfile: UserInterestProfile?,
        types: List<com.example.domain.model.ai.RecommendationType>,
        limitPerSection: Int
    ): Result<com.example.domain.model.ai.RecommendationFeed> {
        return try {
            val response = AiApiClient.service.getRecommendations(
                com.example.data.ai.dto.RecommendationRequestDto(
                    user_id = userId,
                    viewed_product_ids = userProfile?.viewedProductIds ?: emptyList(),
                    favorite_product_ids = userProfile?.favoritedProductIds ?: emptyList(),
                    category_interests = userProfile?.viewedCategories?.keys?.toList() ?: emptyList(),
                    types = types.map { it.name },
                    limit_per_section = limitPerSection
                )
            )
            if (response.isSuccessful) {
                val dto = response.body() ?: return Result.success(generateLocalRecommendations(types, limitPerSection))
                val feed = mapFeed(dto)
                _feed.value = feed
                Result.success(feed)
            } else {
                Result.success(generateLocalRecommendations(types, limitPerSection))
            }
        } catch (e: Exception) {
            Result.success(generateLocalRecommendations(types, limitPerSection))
        }
    }

    override fun observeRecommendations(userId: String?) = _feed.asStateFlow()

    override suspend fun recordInteraction(productId: String, userId: String?, type: com.example.domain.model.ai.RecommendationType) {}

    override suspend fun updateUserProfile(profile: UserInterestProfile) {}

    override suspend fun clearUserProfile(userId: String) { _feed.value = null }

    private fun mapFeed(dto: com.example.data.ai.dto.RecommendationResponseDto) =
        com.example.domain.model.ai.RecommendationFeed(
            userId = dto.user_id ?: "",
            generatedAt = dto.generated_at,
            sections = dto.sections.map { sec ->
                com.example.domain.model.ai.RecommendationSection(
                    type = com.example.domain.model.ai.RecommendationType.values().firstOrNull { it.name == sec.type } ?: com.example.domain.model.ai.RecommendationType.TRENDING,
                    title = sec.title,
                    subtitle = sec.subtitle,
                    algorithm = com.example.domain.model.ai.RecommendationAlgorithm.values().firstOrNull { it.name == sec.algorithm } ?: com.example.domain.model.ai.RecommendationAlgorithm.POPULARITY,
                    items = sec.items.map { item ->
                        com.example.domain.model.ai.RecommendedProduct(
                            productId = item.product_id, title = item.title,
                            price = item.price, currency = item.currency,
                            logoUri = item.logo_uri, merchantName = item.merchant_name,
                            category = item.category, confidenceScore = item.confidence_score,
                            reasonCode = com.example.domain.model.ai.ReasonCode.values().firstOrNull { it.name == item.reason_code } ?: com.example.domain.model.ai.ReasonCode.SAME_CATEGORY,
                            reasonLabel = item.reason_label
                        )
                    }
                )
            }
        )

    private suspend fun generateLocalRecommendations(
        types: List<com.example.domain.model.ai.RecommendationType>,
        limit: Int
    ): com.example.domain.model.ai.RecommendationFeed {
        val products = localProductsProvider()
        val sections = types.take(3).map { type ->
            val items = when (type) {
                com.example.domain.model.ai.RecommendationType.TRENDING ->
                    products.sortedByDescending { it.likes }.take(limit)
                com.example.domain.model.ai.RecommendationType.RECENTLY_VIEWED ->
                    products.sortedByDescending { it.dateAdded }.take(limit)
                else -> products.shuffled().take(limit)
            }
            com.example.domain.model.ai.RecommendationSection(
                type = type,
                title = when (type) {
                    com.example.domain.model.ai.RecommendationType.TRENDING -> "🔥 الأكثر رواجاً"
                    com.example.domain.model.ai.RecommendationType.RECOMMENDED_FOR_YOU -> "✨ مقترح لك"
                    com.example.domain.model.ai.RecommendationType.SIMILAR_PRODUCTS -> "🔗 منتجات مشابهة"
                    else -> "منتجات مختارة"
                },
                subtitle = null,
                algorithm = com.example.domain.model.ai.RecommendationAlgorithm.POPULARITY,
                items = items.map { p ->
                    com.example.domain.model.ai.RecommendedProduct(
                        productId = p.id, title = p.title, price = p.price,
                        currency = p.currency, logoUri = p.logoUri,
                        merchantName = p.merchantName, category = p.category,
                        confidenceScore = 0.6f,
                        reasonCode = com.example.domain.model.ai.ReasonCode.SAME_CATEGORY,
                        reasonLabel = "منتج مميز"
                    )
                }
            )
        }
        return com.example.domain.model.ai.RecommendationFeed(userId = "", sections = sections)
    }
}

class NotificationIntelligenceRepositoryImpl(
    private val cacheDao: AiCacheDao,
    private val productAnalysisRepo: AiProductAnalysisRepositoryImpl,
    private val localProductsProvider: suspend () -> List<ProductEntity>
) : com.example.domain.repository.ai.INotificationIntelligenceRepository {

    private val _notifications = MutableStateFlow<List<com.example.domain.model.ai.SmartNotification>>(emptyList())

    override suspend fun generateNotifications(merchantId: String): Result<List<com.example.domain.model.ai.SmartNotification>> {
        return try {
            val remote = AiApiClient.service.getNotifications(merchantId)
            if (remote.isSuccessful) {
                val body = remote.body() ?: return Result.success(generateLocalNotifications(merchantId))
                val list = body.map { dto ->
                    com.example.domain.model.ai.SmartNotification(
                        id = dto.id, recipientId = dto.recipient_id,
                        type = com.example.domain.model.ai.NotificationType.values().firstOrNull { it.name == dto.type } ?: com.example.domain.model.ai.NotificationType.PRODUCT_NEEDS_BETTER_PHOTOS,
                        priority = com.example.domain.model.ai.NotificationPriority.values().firstOrNull { it.name == dto.priority } ?: com.example.domain.model.ai.NotificationPriority.NORMAL,
                        title = dto.title, message = dto.message,
                        actionLabel = dto.action_label, actionRoute = dto.action_route,
                        metadata = dto.metadata, generatedAt = dto.generated_at,
                        source = com.example.domain.model.ai.NotificationSource.AI_ANALYSIS
                    )
                }
                _notifications.value = list
                Result.success(list)
            } else {
                Result.success(generateLocalNotifications(merchantId))
            }
        } catch (e: Exception) {
            Result.success(generateLocalNotifications(merchantId))
        }
    }

    override fun observeNotifications(merchantId: String) = _notifications.asStateFlow()

    override suspend fun markAsRead(notificationId: String) {
        _notifications.value = _notifications.value.map { if (it.id == notificationId) it.copy(isRead = true) else it }
        try { AiApiClient.service.markNotificationRead(notificationId) } catch (_: Exception) {}
    }

    override suspend fun dismissNotification(notificationId: String) {
        _notifications.value = _notifications.value.map { if (it.id == notificationId) it.copy(isDismissed = true) else it }
        try { AiApiClient.service.deleteNotification(notificationId) } catch (_: Exception) {}
    }

    override suspend fun clearAll(merchantId: String) { _notifications.value = emptyList() }

    override suspend fun getUnreadCount(merchantId: String): Int =
        _notifications.value.count { !it.isRead && !it.isDismissed }

    override suspend fun scheduleWeeklyReport(merchantId: String) {}
    override suspend fun scheduleMonthlyReport(merchantId: String) {}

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
        return notifications.take(20) // cap at 20 local notifications
    }
}

class VisionAiRepositoryImpl(
    private val cacheDao: AiCacheDao,
    private val geminiApiKey: String,
    private val appContext: android.content.Context? = null
) : com.example.domain.repository.ai.IVisionAiRepository {

    private var activeProvider = com.example.domain.repository.ai.VisionAiProvider.GEMINI_VISION

    override suspend fun analyzeImageFromUri(imageUri: android.net.Uri): Result<com.example.domain.model.ai.ImageAnalysis> {
        // Load, downscale and encode the actual image — an empty payload used to
        // be sent here, making the whole vision feature silently useless.
        val base64 = encodeImageToBase64(imageUri)
            ?: return Result.failure(IllegalArgumentException("Cannot read image: $imageUri"))
        return analyzeImageFromBase64(base64, "image/jpeg")
    }

    private fun encodeImageToBase64(uri: android.net.Uri): String? {
        val context = appContext ?: return null
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            val bitmap = android.graphics.BitmapFactory.decodeStream(
                input.buffered(), null,
                android.graphics.BitmapFactory.Options().apply { inSampleSize = computeSampleSize(context.contentResolver.openInputStream(uri)) }
            )
            input.close()
            bitmap ?: return null
            val scaled = scaleBitmap(bitmap, 1024)
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, out)
            if (scaled !== bitmap) bitmap.recycle()
            android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        } catch (e: Exception) {
            null
        }
    }

    private fun computeSampleSize(input: java.io.InputStream?): Int {
        if (input == null) return 1
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try { android.graphics.BitmapFactory.decodeStream(input, null, opts) } catch (_: Exception) { }
        try { input.close() } catch (_: Exception) {}
        var sample = 1
        while ((opts.outWidth / (sample * 2)) >= 1280 || (opts.outHeight / (sample * 2)) >= 1280) sample *= 2
        return sample
    }

    private fun scaleBitmap(bitmap: android.graphics.Bitmap, maxDim: Int): android.graphics.Bitmap {
        val largest = maxOf(bitmap.width, bitmap.height)
        if (largest <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / largest
        return android.graphics.Bitmap.createScaledBitmap(
            bitmap, (bitmap.width * ratio).toInt().coerceAtLeast(1), (bitmap.height * ratio).toInt().coerceAtLeast(1), true
        )
    }

    override suspend fun analyzeImageFromBase64(base64Image: String, mimeType: String): Result<com.example.domain.model.ai.ImageAnalysis> {
        return try {
            val response = AiApiClient.service.analyzeImage(
                com.example.data.ai.dto.VisionAnalysisRequestDto(
                    image_base64 = base64Image,
                    mime_type = mimeType,
                    product_id = null,
                    provider = activeProvider.name
                )
            )
            if (response.isSuccessful) {
                val dto = response.body() ?: return Result.success(defaultImageAnalysis())
                Result.success(com.example.domain.model.ai.ImageAnalysis(
                    score = dto.image_score, isBlurry = dto.is_blurry, blurScore = dto.blur_score,
                    lightingScore = dto.lighting_score, backgroundScore = dto.background_score,
                    productVisibilityScore = dto.visibility_score, angleScore = dto.angle_score,
                    isCropped = dto.is_cropped, appearsFake = dto.appears_fake,
                    fakeConfidence = dto.fake_confidence, isDuplicate = false,
                    issues = dto.issues,
                    resolution = com.example.domain.model.ai.ImageResolution(dto.resolution_width, dto.resolution_height, (dto.resolution_width * dto.resolution_height / 1_000_000f), com.example.domain.model.ai.ResolutionQuality.values().firstOrNull { it.name == dto.resolution_quality } ?: com.example.domain.model.ai.ResolutionQuality.ACCEPTABLE)
                ))
            } else {
                Result.success(defaultImageAnalysis())
            }
        } catch (e: Exception) {
            Result.success(defaultImageAnalysis())
        }
    }

    override suspend fun detectDuplicateImage(imageUri1: android.net.Uri, imageUri2: android.net.Uri) =
        Result.success(com.example.domain.repository.ai.DuplicateDetectionResult(false, 0f, 0.5f))

    override suspend fun detectFakeImage(imageUri: android.net.Uri): Result<com.example.domain.repository.ai.FakeDetectionResult> {
        return analyzeImageFromUri(imageUri).map { analysis ->
            com.example.domain.repository.ai.FakeDetectionResult(
                isFake = analysis.appearsFake,
                hasWatermark = false,
                isStockPhoto = false,
                confidence = analysis.fakeConfidence,
                issues = analysis.issues
            )
        }
    }

    override fun getActiveProvider() = activeProvider
    override fun setActiveProvider(provider: com.example.domain.repository.ai.VisionAiProvider) { activeProvider = provider }

    private fun defaultImageAnalysis() = com.example.domain.model.ai.ImageAnalysis(
        score = 0.5f, isBlurry = false, blurScore = 0f, lightingScore = 0.5f,
        backgroundScore = 0.5f, productVisibilityScore = 0.5f, angleScore = 0.5f,
        isCropped = false, appearsFake = false, fakeConfidence = 0f, isDuplicate = false,
        issues = emptyList(),
        resolution = com.example.domain.model.ai.ImageResolution(0, 0, 0f, com.example.domain.model.ai.ResolutionQuality.ACCEPTABLE)
    )
}
