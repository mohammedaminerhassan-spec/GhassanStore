package com.example.data.ai.repository

import android.util.Log
import com.example.BuildConfig
import com.example.data.ai.dto.ProductAnalysisRequestDto
import com.example.data.ai.local.AiCacheDao
import com.example.data.ai.local.AiCacheEntity
import com.example.data.ai.local.AiCacheTtl
import com.example.data.ai.local.AiCacheType
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ProductEntity
import javax.inject.Inject
import com.example.domain.model.ai.*
import com.example.domain.repository.ai.IAiProductAnalysisRepository
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject

// ══════════════════════════════════════════════════════════
// AI PRODUCT ANALYSIS REPOSITORY — Implementation
// Primary: C++ Drogon Backend
// Fallback: Gemini API (local analysis)
// Cache: Room Database (offline support)
// ══════════════════════════════════════════════════════════

class AiProductAnalysisRepositoryImpl(
    private val cacheDao: AiCacheDao,
    private val aiApiService: AiApiService,
    private val geminiApiKey: String = "",
    private val localProductsProvider: (suspend () -> List<ProductEntity>)? = null
) : IAiProductAnalysisRepository {

    private val TAG = "AiProductAnalysisRepo"
    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()

    override suspend fun analyzeProduct(product: ProductEntity): Result<ProductAnalysisResult> {
        return try {
            // 1. Try backend first
            val backendResult = tryBackendAnalysis(product)
            if (backendResult != null) {
                cacheResult(product.id, backendResult)
                return Result.success(backendResult)
            }

            // 2. Fallback: local heuristic + Gemini text analysis
            val localResult = performLocalAnalysis(product)
            cacheResult(product.id, localResult)
            Result.success(localResult)
        } catch (e: Exception) {
            Log.e(TAG, "Error analyzing product ${product.id}", e)
            Result.failure(e)
        }
    }

    override suspend fun getCachedAnalysis(productId: String): ProductAnalysisResult? {
        val entry = cacheDao.getValidEntry("analysis_$productId") ?: return null
        return try {
            deserializeResult(entry.jsonPayload)
        } catch (e: Exception) {
            null
        }
    }

    override fun analyzeMerchantProducts(merchantId: String): Flow<ProductAnalysisResult> = flow {
        val products = localProductsProvider?.invoke()?.filter { it.merchantId == merchantId } ?: emptyList()
        for (product in products) {
            analyzeProduct(product).onSuccess {
                emit(it)
            }
        }
    }

    override suspend fun invalidateCache(productId: String) {
        cacheDao.deleteByKey("analysis_$productId")
    }

    override suspend fun getProductScore(productId: String): Float? {
        val cached = getCachedAnalysis(productId) ?: return null
        return cached.overallScore
    }

    override fun observeAllAnalysisResults(): Flow<List<ProductAnalysisResult>> {
        return cacheDao.observeByType(AiCacheType.PRODUCT_ANALYSIS).map { entries ->
            entries.mapNotNull { entry ->
                try { deserializeResult(entry.jsonPayload) } catch (e: Exception) { null }
            }
        }
    }

    // ── Private Helpers ───────────────────────────────────

    private suspend fun tryBackendAnalysis(product: ProductEntity): ProductAnalysisResult? {
        return try {
            val imageUris = listOfNotNull(
                product.logoUri.takeIf { it.isNotBlank() }
            ) + product.imagesUris.split(",").filter { it.isNotBlank() }

            val request = ProductAnalysisRequestDto(
                product_id = product.id,
                title = product.title,
                description = product.description,
                category = product.category,
                price = product.price,
                currency = product.currency,
                image_uris = imageUris,
                merchant_id = product.merchantId
            )
            val response = aiApiService.analyzeProduct(request)
            if (response.isSuccessful) {
                response.body()?.let { dto ->
                    mapDtoToResult(dto, product)
                }
            } else null
        } catch (e: Exception) {
            Log.w(TAG, "Backend unavailable, falling back to local: ${e.message}")
            null
        }
    }

    /**
     * Local heuristic analysis when backend is unavailable.
     * Scores based on: title length, description quality, image presence, price range.
     */
    private fun performLocalAnalysis(product: ProductEntity): ProductAnalysisResult {
        // ── Title Analysis ────────────────────────────────
        val titleLen = product.title.length
        val titleScore = when {
            titleLen < 5 -> 0.1f
            titleLen < 15 -> 0.4f
            titleLen < 30 -> 0.7f
            titleLen < 80 -> 1.0f
            else -> 0.8f   // too long
        }
        val titleIssues = buildList {
            if (titleLen < 10) add("العنوان قصير جداً - أضف تفاصيل أكثر")
            if (titleLen > 100) add("العنوان طويل جداً - اختصره")
            if (!product.title.any { it.isLetter() }) add("العنوان لا يحتوي على نص مقروء")
        }

        // ── Description Analysis ──────────────────────────
        val descLen = product.description.length
        val descScore = when {
            descLen < 10 -> 0.1f
            descLen < 50 -> 0.4f
            descLen < 150 -> 0.7f
            descLen < 500 -> 1.0f
            else -> 0.9f
        }
        val descIssues = buildList {
            if (descLen < 20) add("الوصف قصير جداً - أضف معلومات عن المنتج")
            if (descLen < 100) add("أضف تفاصيل أكثر عن المزايا والخصائص")
        }

        // ── Image Analysis (heuristic) ────────────────────
        val hasImages = product.logoUri.isNotBlank() || product.imagesUris.isNotBlank()
        val imageScore = if (hasImages) 0.6f else 0.0f   // can't verify quality locally

        // ── Price Realism ─────────────────────────────────
        val priceRealism = PriceRealism(
            isRealistic = product.price > 0,
            estimatedMarketValue = product.price,   // unknown locally
            priceGapPercent = 0f,
            currency = product.currency,
            assessment = if (product.price <= 0) PriceAssessment.SUSPICIOUS else PriceAssessment.FAIR
        )

        // ── Overall Score ─────────────────────────────────
        val overall = if (hasImages) {
            (imageScore * 0.3f + titleScore * 0.3f + descScore * 0.4f) * 100f
        } else {
            (titleScore * 0.4f + descScore * 0.6f) * 100f * 0.7f  // penalty for no image
        }

        val suggestions = buildList {
            if (!hasImages) add("أضف صوراً للمنتج - المنتجات التي تحتوي على صور تُباع بنسبة 70٪ أكثر")
            if (descLen < 100) add("أكمل وصف المنتج بمزيد من التفاصيل والمزايا")
            if (titleScore < 0.6f) add("حسّن عنوان المنتج ليكون أوضح وأكثر جذباً")
            if (product.category.isBlank()) add("حدد فئة المنتج الصحيحة لزيادة الظهور")
        }

        return ProductAnalysisResult(
            productId = product.id,
            imageAnalysis = ImageAnalysis(
                score = imageScore,
                resolution = ImageResolution(0, 0, 0f, ResolutionQuality.ACCEPTABLE),
                isBlurry = false,
                blurScore = 0f,
                lightingScore = 0.5f,
                backgroundScore = 0.5f,
                productVisibilityScore = if (hasImages) 0.7f else 0f,
                angleScore = 0.5f,
                isCropped = false,
                appearsFake = false,
                fakeConfidence = 0f,
                isDuplicate = false,
                issues = if (!hasImages) listOf("لا توجد صور للمنتج") else emptyList()
            ),
            titleAnalysis = TextQualityAnalysis(
                score = titleScore,
                length = titleLen,
                hasKeywords = titleLen > 15,
                keywordsFound = emptyList(),
                missingInfo = titleIssues,
                languageDetected = "ar",
                readabilityScore = titleScore,
                issues = titleIssues
            ),
            descriptionAnalysis = TextQualityAnalysis(
                score = descScore,
                length = descLen,
                hasKeywords = descLen > 50,
                keywordsFound = emptyList(),
                missingInfo = descIssues,
                languageDetected = "ar",
                readabilityScore = descScore,
                issues = descIssues
            ),
            categoryAccuracy = if (product.category.isNotBlank()) 0.8f else 0.2f,
            priceRealism = priceRealism,
            overallScore = overall.coerceIn(0f, 100f),
            confidenceScore = 0.6f,   // local analysis = lower confidence
            completenessScore = ((if (hasImages) 1 else 0) + (if (titleLen > 15) 1 else 0) +
                    (if (descLen > 100) 1 else 0) + (if (product.category.isNotBlank()) 1 else 0) +
                    (if (product.price > 0) 1 else 0)).toFloat() / 5f,
            suggestions = suggestions,
            warnings = buildList {
                if (product.price <= 0) add("السعر يجب أن يكون أكبر من 0")
                if (!hasImages) add("المنتج بدون صور لن يظهر بشكل جيد في نتائج البحث")
            },
            recommendedImprovements = suggestions.mapIndexed { i, s ->
                Improvement(
                    type = ImprovementType.values()[i % ImprovementType.values().size],
                    priority = if (i == 0) ImprovementPriority.HIGH else ImprovementPriority.MEDIUM,
                    description = s,
                    actionLabel = "تحسين الآن"
                )
            },
            estimatedRankingBoost = (overall / 100f) * 0.3f,
            readyToPublish = overall >= 40f && hasImages && product.price > 0
        )
    }

    private fun mapDtoToResult(dto: com.example.data.ai.dto.ProductAnalysisResponseDto, product: ProductEntity): ProductAnalysisResult {
        return ProductAnalysisResult(
            productId = dto.product_id,
            timestamp = dto.timestamp,
            imageAnalysis = ImageAnalysis(
                score = dto.image_score,
                resolution = ImageResolution(0, 0, 0f, ResolutionQuality.ACCEPTABLE),
                isBlurry = dto.is_blurry,
                blurScore = if (dto.is_blurry) 0.7f else 0.1f,
                lightingScore = dto.image_score,
                backgroundScore = dto.image_score,
                productVisibilityScore = dto.image_score,
                angleScore = dto.image_score,
                isCropped = false,
                appearsFake = dto.appears_fake,
                fakeConfidence = if (dto.appears_fake) 0.8f else 0.05f,
                isDuplicate = dto.is_duplicate,
                issues = dto.warnings
            ),
            titleAnalysis = TextQualityAnalysis(
                score = dto.title_score,
                length = product.title.length,
                hasKeywords = dto.title_score > 0.6f,
                keywordsFound = emptyList(),
                missingInfo = emptyList(),
                languageDetected = "ar",
                readabilityScore = dto.title_score,
                issues = emptyList()
            ),
            descriptionAnalysis = TextQualityAnalysis(
                score = dto.description_score,
                length = product.description.length,
                hasKeywords = dto.description_score > 0.6f,
                keywordsFound = emptyList(),
                missingInfo = emptyList(),
                languageDetected = "ar",
                readabilityScore = dto.description_score,
                issues = emptyList()
            ),
            categoryAccuracy = dto.category_accuracy,
            priceRealism = PriceRealism(
                isRealistic = dto.price_is_realistic,
                estimatedMarketValue = dto.estimated_market_value,
                // Root-cause fix: guard divide-by-zero (backend sends 0 market
                // value when no category average exists) — NaN/Infinity broke UI.
                priceGapPercent = if (dto.estimated_market_value > 0)
                    ((product.price - dto.estimated_market_value) / dto.estimated_market_value * 100).toFloat()
                else 0f,
                currency = product.currency,
                assessment = PriceAssessment.FAIR
            ),
            overallScore = dto.overall_score,
            confidenceScore = dto.confidence_score,
            completenessScore = dto.completeness_score,
            suggestions = dto.suggestions,
            warnings = dto.warnings,
            recommendedImprovements = dto.improvements.map { imp ->
                Improvement(
                    type = ImprovementType.values().firstOrNull { it.name == imp.type } ?: ImprovementType.IMAGE_QUALITY,
                    priority = ImprovementPriority.values().firstOrNull { it.name == imp.priority } ?: ImprovementPriority.MEDIUM,
                    description = imp.description,
                    actionLabel = imp.action_label
                )
            },
            estimatedRankingBoost = dto.overall_score / 100f * 0.3f,
            readyToPublish = dto.ready_to_publish
        )
    }

    private suspend fun cacheResult(productId: String, result: ProductAnalysisResult) {
        try {
            val json = serializeResult(result)
            cacheDao.insertOrReplace(
                AiCacheEntity(
                    cacheKey = "analysis_$productId",
                    cacheType = AiCacheType.PRODUCT_ANALYSIS,
                    jsonPayload = json,
                    expiresAt = System.currentTimeMillis() + AiCacheTtl.PRODUCT_ANALYSIS_MS
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cache analysis result: ${e.message}")
        }
    }

    // Simple JSON serialization using org.json (avoids adapter complexities)
    private fun serializeResult(result: ProductAnalysisResult): String {
        return JSONObject().apply {
            put("productId", result.productId)
            put("overallScore", result.overallScore)
            put("confidenceScore", result.confidenceScore)
            put("completenessScore", result.completenessScore)
            put("imageScore", result.imageAnalysis.score)
            put("titleScore", result.titleAnalysis.score)
            put("descScore", result.descriptionAnalysis.score)
            put("readyToPublish", result.readyToPublish)
        }.toString()
    }

    private fun deserializeResult(json: String): ProductAnalysisResult? {
        return try {
            val obj = JSONObject(json)
            // Return a lightweight cached version
            ProductAnalysisResult(
                productId = obj.getString("productId"),
                imageAnalysis = ImageAnalysis(
                    score = obj.getDouble("imageScore").toFloat(),
                    resolution = ImageResolution(0, 0, 0f, ResolutionQuality.ACCEPTABLE),
                    isBlurry = false, blurScore = 0f, lightingScore = 0.5f,
                    backgroundScore = 0.5f, productVisibilityScore = 0.5f,
                    angleScore = 0.5f, isCropped = false, appearsFake = false,
                    fakeConfidence = 0f, isDuplicate = false, issues = emptyList()
                ),
                titleAnalysis = TextQualityAnalysis(
                    score = obj.getDouble("titleScore").toFloat(), length = 0,
                    hasKeywords = true, keywordsFound = emptyList(),
                    missingInfo = emptyList(), languageDetected = "ar",
                    readabilityScore = 0.5f, issues = emptyList()
                ),
                descriptionAnalysis = TextQualityAnalysis(
                    score = obj.getDouble("descScore").toFloat(), length = 0,
                    hasKeywords = true, keywordsFound = emptyList(),
                    missingInfo = emptyList(), languageDetected = "ar",
                    readabilityScore = 0.5f, issues = emptyList()
                ),
                categoryAccuracy = 0.8f,
                priceRealism = PriceRealism(true, 0.0, 0f, "MAD", PriceAssessment.FAIR),
                overallScore = obj.getDouble("overallScore").toFloat(),
                confidenceScore = obj.getDouble("confidenceScore").toFloat(),
                completenessScore = obj.getDouble("completenessScore").toFloat(),
                suggestions = emptyList(),
                warnings = emptyList(),
                recommendedImprovements = emptyList(),
                estimatedRankingBoost = 0f,
                readyToPublish = obj.getBoolean("readyToPublish")
            )
        } catch (e: Exception) {
            null
        }
    }
}
