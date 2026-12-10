package com.example.data.ai.repository
import com.example.data.ai.local.AiCacheDao
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ProductEntity
import com.example.domain.model.ai.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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
            } else if (response.code() == 401 || response.code() == 429 || response.code() >= 500) {
                // Auth/rate-limit/server failures must surface as failures:
                // dressing the local fallback up as success hid expired
                // sessions and outages behind plausible-looking content.
                // (Genuine offline — no HTTP response at all — still falls
                // back to local recommendations in the catch below.)
                Result.failure(Exception("recommendations_http_${response.code()}"))
            } else {
                Result.success(generateLocalRecommendations(effectiveProfile, types, limitPerSection))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.success(generateLocalRecommendations(effectiveProfile, types, limitPerSection))
        }
    }
    override fun observeRecommendations(userId: String?) = _feed.asStateFlow()
    private val profileLock = Any()
    private val learnedViews = mutableMapOf<String, Int>()
    private val learnedFavorites = mutableSetOf<String>()
    private val learnedCategories = mutableMapOf<String, Int>()
    override suspend fun recordInteraction(productId: String, userId: String?, type: com.example.domain.model.ai.RecommendationType) {
        if (productId.isBlank()) return
        synchronized(profileLock) {
            when (type) {
                com.example.domain.model.ai.RecommendationType.RECENTLY_VIEWED -> learnedViews[productId] = (learnedViews[productId] ?: 0) + 1
                else -> learnedViews[productId] = (learnedViews[productId] ?: 0) + 1
            }
        }
        try {
            val products = localProductsProvider()
            val cat = products.firstOrNull { it.id == productId }?.category
            if (!cat.isNullOrBlank()) synchronized(profileLock) {
                learnedCategories[cat] = (learnedCategories[cat] ?: 0) + 1
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {}
    }
    override suspend fun updateUserProfile(profile: UserInterestProfile) {
        synchronized(profileLock) {
            profile.viewedProductIds.forEach { learnedViews[it] = (learnedViews[it] ?: 0) + 1 }
            learnedFavorites.addAll(profile.favoritedProductIds)
            profile.viewedCategories.forEach { (k, v) ->
                learnedCategories[k] = (learnedCategories[k] ?: 0) + v
            }
        }
    }
    private fun mergeProfile(base: UserInterestProfile?): UserInterestProfile? {
        val (lv, lf, lc) = synchronized(profileLock) {
            Triple(learnedViews.toMap(), learnedFavorites.toSet(), learnedCategories.toMap())
        }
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
        synchronized(profileLock) {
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
                        confidenceScore = 0f,
                        reasonCode = com.example.domain.model.ai.ReasonCode.SAME_CATEGORY,
                        reasonLabel = "منتج مميز"
                    )
                }
            )
        }
        return com.example.domain.model.ai.RecommendationFeed(userId = "", sections = sections)
    }
}
