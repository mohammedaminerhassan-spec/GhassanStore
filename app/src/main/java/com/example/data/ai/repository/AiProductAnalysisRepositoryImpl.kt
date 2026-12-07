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
class AiProductAnalysisRepositoryImpl(
    private val cacheDao: AiCacheDao,
    private val aiApiService: AiApiService,
    private val geminiApiKey: String = "",
    private val localProductsProvider: (suspend () -> List<ProductEntity>)? = null
) : IAiProductAnalysisRepository {
    private val TAG = "AiProductAnalysisRepo"
    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private fun analysisCacheKey(productId: String) = "analysis_v2_$productId"
    override suspend fun analyzeProduct(product: ProductEntity): Result<ProductAnalysisResult> {
        return try {
            val backendResult = tryBackendAnalysis(product)
            if (backendResult != null) {
                cacheResult(product.id, backendResult)
                return Result.success(backendResult)
            }
            val localResult = performLocalAnalysis(product)
            cacheResult(product.id, localResult)
            Result.success(localResult)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error analyzing product ${product.id}", e)
            Result.failure(e)
        }
    }
    override suspend fun getCachedAnalysis(productId: String): ProductAnalysisResult? {
        val entry = cacheDao.getValidEntry(analysisCacheKey(productId)) ?: return null
        return try {
            deserializeResult(entry.jsonPayload)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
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
        cacheDao.deleteByKey(analysisCacheKey(productId))
    }
    override suspend fun getProductScore(productId: String): Float? {
        val cached = getCachedAnalysis(productId) ?: return null
        return cached.overallScore
    }
    override fun observeAllAnalysisResults(): Flow<List<ProductAnalysisResult>> {
        return cacheDao.observeByType(AiCacheType.PRODUCT_ANALYSIS).map { entries ->
            entries.filter { it.cacheKey.startsWith("analysis_v2_") }.mapNotNull { entry ->
                try { deserializeResult(entry.jsonPayload) } catch (e: Exception) { null }
            }
        }
    }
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
                    // The backend labels heuristic-v1 non-authoritative. Never
                    // display its synthetic image/market values as real AI analysis.
                    if (dto.authoritative) mapDtoToResult(dto, product) else null
                }
            } else null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Backend unavailable, falling back to local: ${e.message}")
            null
        }
    }
    private fun performLocalAnalysis(product: ProductEntity): ProductAnalysisResult {
        val titleLen = product.title.length
        val titleScore = when {
            titleLen < 5 -> 0.1f
            titleLen < 15 -> 0.4f
            titleLen < 30 -> 0.7f
            titleLen < 80 -> 1.0f
            else -> 0.8f
        }
        val titleIssues = buildList {
            if (titleLen < 10) add("العنوان قصير جداً - أضف تفاصيل أكثر")
            if (titleLen > 100) add("العنوان طويل جداً - اختصره")
            if (!product.title.any { it.isLetter() }) add("العنوان لا يحتوي على نص مقروء")
        }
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
        val hasImages = product.logoUri.isNotBlank() || product.imagesUris.isNotBlank()
        // Local fallback checks text/field completeness only. Image presence is
        // not evidence about sharpness, lighting, authenticity or duplicates.
        val priceRealism = PriceRealism(
            isRealistic = false,
            estimatedMarketValue = 0.0,
            priceGapPercent = 0f,
            currency = product.currency,
            assessment = if (product.price <= 0) PriceAssessment.SUSPICIOUS else PriceAssessment.UNKNOWN,
            marketEstimateAvailable = false
        )
        val overall = ((titleScore * 0.5f + descScore * 0.5f) * 100f *
            (if (hasImages) 1.0f else 0.7f)).coerceIn(0f, 100f)
        val suggestions = buildList {
            if (!hasImages) add("أضف صوراً واضحة للمنتج")
            if (descLen < 100) add("أكمل وصف المنتج بمزيد من التفاصيل والمزايا")
            if (titleScore < 0.6f) add("حسّن عنوان المنتج ليكون أوضح وأكثر جذباً")
            if (product.category.isBlank()) add("حدد فئة المنتج الصحيحة لزيادة الظهور")
        }
        return ProductAnalysisResult(
            productId = product.id,
            imageAnalysis = ImageAnalysis(
                score = 0f,
                resolution = ImageResolution(0, 0, 0f, ResolutionQuality.UNKNOWN),
                isBlurry = false,
                blurScore = 0f,
                lightingScore = 0f,
                backgroundScore = 0f,
                productVisibilityScore = 0f,
                angleScore = 0f,
                isCropped = false,
                appearsFake = false,
                fakeConfidence = 0f,
                isDuplicate = false,
                issues = if (!hasImages) listOf("لا توجد صور للمنتج")
                    else listOf("تحليل جودة الصورة غير متاح؛ لم يتم فحص البكسلات"),
                visionAvailable = false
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
            overallScore = overall,
            confidenceScore = 0f,
            completenessScore = ((if (hasImages) 1 else 0) + (if (titleLen > 15) 1 else 0) +
                    (if (descLen > 100) 1 else 0) + (if (product.category.isNotBlank()) 1 else 0) +
                    (if (product.price > 0) 1 else 0)).toFloat() / 5f,
            suggestions = suggestions,
            warnings = buildList {
                add("هذا تقدير محلي إرشادي للنصوص والحقول، وليس تحليلاً بصرياً موثوقاً")
                add("لم تتم مقارنة السعر ببيانات سوق فعلية")
                if (hasImages) add("تحليل جودة الصور غير متاح حالياً")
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
            estimatedRankingBoost = 0f,
            readyToPublish = overall >= 40f && hasImages && product.price > 0,
            analysisSource = "local-heuristic",
            imageAnalysisAvailable = false
        )
    }
    private fun mapDtoToResult(dto: com.example.data.ai.dto.ProductAnalysisResponseDto, product: ProductEntity): ProductAnalysisResult {
        val visionAvailable = dto.authoritative && dto.image_analysis_available
        val marketEstimateAvailable = dto.authoritative && dto.market_estimate_available
        return ProductAnalysisResult(
            productId = dto.product_id,
            timestamp = dto.timestamp,
            imageAnalysis = ImageAnalysis(
                score = if (visionAvailable) dto.image_score else 0f,
                resolution = ImageResolution(0, 0, 0f, if (visionAvailable) ResolutionQuality.ACCEPTABLE else ResolutionQuality.UNKNOWN),
                isBlurry = visionAvailable && dto.is_blurry,
                blurScore = if (visionAvailable && dto.is_blurry) 0.7f else 0f,
                lightingScore = if (visionAvailable) dto.image_score else 0f,
                backgroundScore = if (visionAvailable) dto.image_score else 0f,
                productVisibilityScore = if (visionAvailable) dto.image_score else 0f,
                angleScore = if (visionAvailable) dto.image_score else 0f,
                isCropped = false,
                appearsFake = dto.appears_fake,
                fakeConfidence = if (dto.appears_fake) 0.8f else 0.05f,
                isDuplicate = visionAvailable && dto.is_duplicate,
                issues = if (visionAvailable) dto.warnings
                    else dto.warnings + "تحليل جودة الصورة غير متاح من هذا المصدر",
                visionAvailable = visionAvailable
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
                isRealistic = marketEstimateAvailable && dto.price_is_realistic,
                estimatedMarketValue = if (marketEstimateAvailable) dto.estimated_market_value else 0.0,
                priceGapPercent = if (marketEstimateAvailable && dto.estimated_market_value > 0)
                    ((product.price - dto.estimated_market_value) / dto.estimated_market_value * 100).toFloat()
                else 0f,
                currency = product.currency,
                assessment = if (marketEstimateAvailable) PriceAssessment.FAIR else PriceAssessment.UNKNOWN,
                marketEstimateAvailable = marketEstimateAvailable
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
            readyToPublish = dto.ready_to_publish,
            analysisSource = dto.model,
            imageAnalysisAvailable = visionAvailable
        )
    }
    private suspend fun cacheResult(productId: String, result: ProductAnalysisResult) {
        try {
            val json = serializeResult(result)
            cacheDao.insertOrReplace(
                AiCacheEntity(
                    cacheKey = analysisCacheKey(productId),
                    cacheType = AiCacheType.PRODUCT_ANALYSIS,
                    jsonPayload = json,
                    expiresAt = System.currentTimeMillis() + AiCacheTtl.PRODUCT_ANALYSIS_MS
                )
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cache analysis result: ${e.message}")
        }
    }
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
            put("analysisSource", result.analysisSource)
            put("imageAnalysisAvailable", result.imageAnalysisAvailable)
            put("visionAvailable", result.imageAnalysis.visionAvailable)
            put("marketEstimateAvailable", result.priceRealism.marketEstimateAvailable)
        }.toString()
    }
    private fun deserializeResult(json: String): ProductAnalysisResult? {
        return try {
            val obj = JSONObject(json)
            ProductAnalysisResult(
                productId = obj.getString("productId"),
                imageAnalysis = ImageAnalysis(
                    score = obj.getDouble("imageScore").toFloat(),
                    resolution = ImageResolution(0, 0, 0f, ResolutionQuality.UNKNOWN),
                    isBlurry = false, blurScore = 0f, lightingScore = 0f,
                    backgroundScore = 0f, productVisibilityScore = 0f,
                    angleScore = 0f, isCropped = false, appearsFake = false,
                    fakeConfidence = 0f, isDuplicate = false,
                    issues = listOf("تحليل جودة الصورة غير متاح؛ لم يتم فحص البكسلات"),
                    visionAvailable = obj.optBoolean("visionAvailable", false)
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
                priceRealism = PriceRealism(false, 0.0, 0f, "MAD", PriceAssessment.UNKNOWN, marketEstimateAvailable = obj.optBoolean("marketEstimateAvailable", false)),
                overallScore = obj.getDouble("overallScore").toFloat(),
                confidenceScore = obj.getDouble("confidenceScore").toFloat(),
                completenessScore = obj.getDouble("completenessScore").toFloat(),
                suggestions = emptyList(),
                warnings = emptyList(),
                recommendedImprovements = emptyList(),
                estimatedRankingBoost = 0f,
                readyToPublish = obj.getBoolean("readyToPublish"),
                analysisSource = obj.optString("analysisSource", "local-heuristic"),
                imageAnalysisAvailable = obj.optBoolean("imageAnalysisAvailable", false)
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
