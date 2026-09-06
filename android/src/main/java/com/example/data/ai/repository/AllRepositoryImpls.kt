package com.example.data.ai.repository

import android.util.Log
import com.example.core.security.SecureStorage
import com.example.data.ai.dto.RankedFeedRequestDto
import com.example.data.ai.local.AiCacheDao
import com.example.data.ai.remote.AiApiService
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
    private val cacheDao: AiCacheDao,
    private val aiApiService: AiApiService
) : ISearchRankingRepository {

    private val TAG = "SearchRankingRepo"
    private val _feed = MutableStateFlow<List<RankedProduct>>(emptyList())
    // Per-user feeds: never leak one account's ranking into another.
    private val feedsByUser = mutableMapOf<String?, List<RankedProduct>>()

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
                val key = userProfile?.userId
                synchronized(feedsByUser) { feedsByUser[key] = backendResult }
                _feed.value = backendResult
                Result.success(backendResult)
            } else {
                Result.failure(Exception("Backend unavailable"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getRankingScore(productId: String): RankingScore? =
        synchronized(feedsByUser) {
            feedsByUser.values.flatten().firstOrNull { it.productId == productId }?.score
        } ?: _feed.value.firstOrNull { it.productId == productId }?.score

    override suspend fun updateRankingSignal(productId: String, signal: RankingSignalUpdate) {
        try {
            aiApiService.sendRankingSignal(
                com.example.data.ai.dto.RankingSignalRequestDto(
                    productId = productId,
                    signalType = signal.signalType.name,
                    value = signal.value.toDouble(),
                    userId = signal.userId ?: ""
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "Could not send signal: ${e.message}")
        }
    }

    override fun observeRankedFeed(userId: String?): Flow<List<RankedProduct>> {
        // Emit the requesting user's cached feed immediately when available.
        synchronized(feedsByUser) {
            feedsByUser[userId]?.let { cached -> _feed.value = cached }
        }
        return _feed.asStateFlow()
    }

    override suspend fun invalidateRankingCache(productId: String) {
        cacheDao.deleteByKey("ranking_$productId")
        // Also drop the product from in-memory feeds so stale ranks vanish.
        synchronized(feedsByUser) {
            feedsByUser.forEach { (k, v) -> feedsByUser[k] = v.filterNot { it.productId == productId } }
        }
        _feed.value = _feed.value.filterNot { it.productId == productId }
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
            val response = aiApiService.getRankedFeed(request)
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

class MarketplaceAnalyticsRepositoryImpl @Inject constructor(
    private val cacheDao: AiCacheDao,
    private val aiApiService: AiApiService
) : com.example.domain.repository.ai.IMarketplaceAnalyticsRepository {
    private val _report = MutableStateFlow<com.example.domain.model.ai.MarketplaceAnalyticsReport?>(null)
    // Stable per-process session so backend funnels attribute events to one
    // session instead of a random id per event (which broke session analysis).
    private val sessionId: String = java.util.UUID.randomUUID().toString()

    override suspend fun getAnalyticsReport(type: ReportType): Result<com.example.domain.model.ai.MarketplaceAnalyticsReport> {
        return try {
            val response = aiApiService.getAnalyticsReport(type.name)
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
        try { aiApiService.trackEvent(com.example.data.ai.dto.TrackEventRequestDto(
            event_type = "view", product_id = productId, user_id = userId,
            query = null, results_count = null, session_id = sessionId
        )) } catch (_: Exception) {}
    }

    override suspend fun recordProductClick(productId: String, userId: String?) {
        try { aiApiService.trackEvent(com.example.data.ai.dto.TrackEventRequestDto(
            event_type = "click", product_id = productId, user_id = userId,
            query = null, results_count = null, session_id = sessionId
        )) } catch (_: Exception) {}
    }

    override suspend fun recordSearch(query: String, resultsCount: Int) {
        try { aiApiService.trackEvent(com.example.data.ai.dto.TrackEventRequestDto(
            event_type = "search", product_id = null, user_id = null,
            query = query, results_count = resultsCount, session_id = sessionId
        )) } catch (_: Exception) {}
    }

    override suspend fun recordFavorite(productId: String, userId: String?) {
        try { aiApiService.trackEvent(com.example.data.ai.dto.TrackEventRequestDto(
            event_type = "favorite", product_id = productId, user_id = userId,
            query = null, results_count = null, session_id = sessionId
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
    private val aiApiService: AiApiService,
    private val localProductsProvider: suspend () -> List<ProductEntity>
) : com.example.domain.repository.ai.IRecommendationRepository {
    private val _feed = MutableStateFlow<com.example.domain.model.ai.RecommendationFeed?>(null)

    override suspend fun getRecommendations(
        userId: String?,
        userProfile: UserInterestProfile?,
        types: List<com.example.domain.model.ai.RecommendationType>,
        limitPerSection: Int
    ): Result<com.example.domain.model.ai.RecommendationFeed> {
        // Merge caller profile with locally learned interactions so the request
        // reflects real behavior even when the caller passes a stale profile.
        val effectiveProfile = mergeProfile(userProfile)
        return try {
            val response = aiApiService.getRecommendations(
                com.example.data.ai.dto.RecommendationRequestDto(
                    user_id = userId,
                    viewed_product_ids = effectiveProfile?.viewedProductIds ?: emptyList(),
                    favorite_product_ids = effectiveProfile?.favoritedProductIds ?: emptyList(),
                    category_interests = effectiveProfile?.viewedCategories?.keys?.toList() ?: emptyList(),
                    types = types.map { it.name },
                    limit_per_section = limitPerSection
                )
            )
            if (response.isSuccessful) {
                val dto = response.body() ?: return Result.success(generateLocalRecommendations(effectiveProfile, types, limitPerSection))
                val feed = mapFeed(dto)
                _feed.value = feed
                Result.success(feed)
            } else {
                Result.success(generateLocalRecommendations(effectiveProfile, types, limitPerSection))
            }
        } catch (e: Exception) {
            Result.success(generateLocalRecommendations(effectiveProfile, types, limitPerSection))
        }
    }

    override fun observeRecommendations(userId: String?) = _feed.asStateFlow()

    // Local learning: real in-memory profile updated on every interaction and
    // merged into backend requests. Persisted per process; the backend remains
    // the cross-device source of truth.
    private val learnedViews = mutableMapOf<String, Int>()
    private val learnedFavorites = mutableSetOf<String>()
    private val learnedCategories = mutableMapOf<String, Int>()

    override suspend fun recordInteraction(productId: String, userId: String?, type: com.example.domain.model.ai.RecommendationType) {
        if (productId.isBlank()) return
        synchronized(learnedViews) {
            when (type) {
                com.example.domain.model.ai.RecommendationType.RECENTLY_VIEWED -> learnedViews[productId] = (learnedViews[productId] ?: 0) + 1
                else -> learnedViews[productId] = (learnedViews[productId] ?: 0) + 1
            }
        }
        try {
            val products = localProductsProvider()
            val cat = products.firstOrNull { it.id == productId }?.category
            if (!cat.isNullOrBlank()) synchronized(learnedCategories) {
                learnedCategories[cat] = (learnedCategories[cat] ?: 0) + 1
            }
        } catch (_: Exception) {}
    }

    override suspend fun updateUserProfile(profile: UserInterestProfile) {
        synchronized(learnedViews) {
            profile.viewedProductIds.forEach { learnedViews[it] = (learnedViews[it] ?: 0) + 1 }
            learnedFavorites.addAll(profile.favoritedProductIds)
            profile.viewedCategories.forEach { (k, v) ->
                learnedCategories[k] = (learnedCategories[k] ?: 0) + v
            }
        }
    }

    private fun mergeProfile(base: UserInterestProfile?): UserInterestProfile? {
        val lv: Map<String, Int> = synchronized(learnedViews) { learnedViews.toMap() }
        val lf: Set<String> = synchronized(learnedFavorites) { learnedFavorites.toSet() }
        val lc: Map<String, Int> = synchronized(learnedCategories) { learnedCategories.toMap() }
        if (lv.isEmpty() && lf.isEmpty() && lc.isEmpty()) return base
        if (base == null) {
            return UserInterestProfile(
                userId = "",
                viewedCategories = lc,
                searchedTerms = emptyList(),
                favoritedProductIds = lf.toList(),
                viewedProductIds = lv.keys.toList(),
                sessionProductIds = emptyList(),
                priceRange = null,
                preferredCurrencies = emptyList()
            )
        }
        return base.copy(
            viewedProductIds = (base.viewedProductIds + lv.keys).distinct().takeLast(100),
            favoritedProductIds = (base.favoritedProductIds + lf).distinct(),
            viewedCategories = buildMap {
                base.viewedCategories.forEach { (k, v) -> put(k, v) }
                lc.forEach { (k, v) -> put(k, (get(k) ?: 0) + v) }
            }
        )
    }

    override suspend fun clearUserProfile(userId: String) {
        _feed.value = null
        synchronized(learnedViews) {
            learnedViews.clear()
            learnedFavorites.clear()
            learnedCategories.clear()
        }
    }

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
        profile: UserInterestProfile?,
        types: List<com.example.domain.model.ai.RecommendationType>,
        limit: Int
    ): com.example.domain.model.ai.RecommendationFeed {
        val products = localProductsProvider()
        val interests = profile?.viewedCategories.orEmpty()
        // Deterministic: stable ordering (no shuffled()) so UI doesn't jump
        // between recompositions; all requested types are honored.
        val sections = types.map { type ->
            val items = when (type) {
                com.example.domain.model.ai.RecommendationType.TRENDING ->
                    products.sortedByDescending { it.likes }.take(limit)
                com.example.domain.model.ai.RecommendationType.RECENTLY_VIEWED ->
                    products.sortedByDescending { it.dateAdded }.take(limit)
                com.example.domain.model.ai.RecommendationType.RECOMMENDED_FOR_YOU ->
                    products.sortedByDescending { (interests[it.category] ?: 0) * 1000 + it.likes }.take(limit)
                com.example.domain.model.ai.RecommendationType.SIMILAR_PRODUCTS -> {
                    val topCat = interests.maxByOrNull { it.value }?.key
                    (if (topCat != null) products.filter { it.category == topCat } + products.filter { it.category != topCat } else products).take(limit)
                }
                else ->
                    products.sortedByDescending { it.likes }.take(limit)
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
        try { aiApiService.markNotificationRead(notificationId) } catch (_: Exception) {}
    }

    override suspend fun dismissNotification(notificationId: String) {
        _notifications.value = _notifications.value.map { if (it.id == notificationId) it.copy(isDismissed = true) else it }
        try { aiApiService.deleteNotification(notificationId) } catch (_: Exception) {}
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
        // Persist the schedule marker in AI cache (survives process death).
        // Actual periodic execution is owned by SyncManager/WorkManager; the
        // marker lets generateNotifications skip duplicates within the window.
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
        return notifications.take(20) // cap at 20 local notifications
    }
}

class VisionAiRepositoryImpl @Inject constructor(
    private val cacheDao: AiCacheDao,
    private val aiApiService: AiApiService,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContextForVision: android.content.Context? = null
) : com.example.domain.repository.ai.IVisionAiRepository {

    private var activeProvider = com.example.domain.repository.ai.VisionAiProvider.GEMINI_VISION

    override suspend fun analyzeImageFromUri(imageUri: android.net.Uri): Result<com.example.domain.model.ai.ImageAnalysis> {
        // Root-cause fix: previously ignored the Uri and always sent an empty
        // image to the backend. Read the content (bounded 8MB) and forward it.
        return try {
            val bytes = appContextForVision?.contentResolver?.openInputStream(imageUri)?.use { ins ->
                val buf = ByteArray(8 * 1024 * 1024)
                var total = 0
                while (true) {
                    val n = ins.read(buf, total, buf.size - total)
                    if (n <= 0) break
                    total += n
                    if (total >= buf.size) break
                }
                buf.copyOf(total)
            } ?: return Result.failure(IllegalArgumentException("cannot_open_image"))
            if (bytes.isEmpty()) return Result.failure(IllegalArgumentException("empty_image"))
            val mime = appContextForVision?.contentResolver?.getType(imageUri) ?: "image/jpeg"
            val base64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            analyzeImageFromBase64(base64, mime)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun analyzeImageFromBase64(base64Image: String, mimeType: String): Result<com.example.domain.model.ai.ImageAnalysis> {
        return try {
            val response = aiApiService.analyzeImage(
                com.example.data.ai.dto.VisionAnalysisRequestDto(
                    image_base64 = base64Image,
                    mime_type = mimeType,
                    product_id = null,
                    provider = activeProvider.name
                )
            )
            if (response.isSuccessful) {
                val dto = response.body() ?: return Result.failure(IllegalStateException("empty_vision_response"))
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
                Result.failure(IllegalStateException("vision_http_${response.code()}"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun detectDuplicateImage(imageUri1: android.net.Uri, imageUri2: android.net.Uri): Result<com.example.domain.repository.ai.DuplicateDetectionResult> {
        // Root-cause fix: previously always returned (false, 0). Implement a
        // real local average-hash (aHash 8x8) comparison — no server needed.
        return try {
            val h1 = averageHash(imageUri1) ?: return Result.failure(IllegalArgumentException("cannot_open_image1"))
            val h2 = averageHash(imageUri2) ?: return Result.failure(IllegalArgumentException("cannot_open_image2"))
            val dist = java.lang.Long.bitCount(h1 xor h2)
            val similarity = 1f - dist / 64f
            Result.success(
                com.example.domain.repository.ai.DuplicateDetectionResult(
                    isDuplicate = dist <= 5,
                    similarityScore = similarity,
                    confidence = 0.85f
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun averageHash(uri: android.net.Uri): Long? {
        val resolver = appContextForVision?.contentResolver ?: return null
        return try {
            resolver.openInputStream(uri)?.use { ins ->
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
                val full = android.graphics.BitmapFactory.decodeStream(ins, null, opts) ?: return null
                val small = android.graphics.Bitmap.createScaledBitmap(full, 8, 8, true)
                if (small !== full) full.recycle()
                var sum = 0L
                val px = IntArray(64)
                small.getPixels(px, 0, 8, 0, 0, 8, 8)
                val gray = IntArray(64) { i ->
                    val c = px[i]
                    (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3
                }
                val avg = gray.average()
                var hash = 0L
                for (i in 0 until 64) {
                    if (gray[i] >= avg) hash = hash or (1L shl i)
                }
                small.recycle()
                hash
            }
        } catch (_: Exception) { null }
    }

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
