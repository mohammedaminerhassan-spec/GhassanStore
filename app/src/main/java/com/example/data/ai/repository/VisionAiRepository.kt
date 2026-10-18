package com.example.data.ai.repository
import com.example.data.ai.local.AiCacheDao
import com.example.data.ai.remote.AiApiService
import javax.inject.Inject
class VisionAiRepositoryImpl @Inject constructor(
    private val cacheDao: AiCacheDao,
    private val aiApiService: AiApiService,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContextForVision: android.content.Context? = null
) : com.example.domain.repository.ai.IVisionAiRepository {
    private var activeProvider = com.example.domain.repository.ai.VisionAiProvider.GEMINI_VISION
    override suspend fun analyzeImageFromUri(imageUri: android.net.Uri): Result<com.example.domain.model.ai.ImageAnalysis> {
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
                val dto = response.body() ?: return Result.success(defaultImageAnalysis())
                if (!dto.authoritative) return Result.success(defaultImageAnalysis())
                Result.success(com.example.domain.model.ai.ImageAnalysis(
                    score = dto.image_score, isBlurry = dto.is_blurry, blurScore = dto.blur_score,
                    lightingScore = dto.lighting_score, backgroundScore = dto.background_score,
                    productVisibilityScore = dto.visibility_score, angleScore = dto.angle_score,
                    isCropped = dto.is_cropped, appearsFake = dto.appears_fake,
                    fakeConfidence = dto.fake_confidence, isDuplicate = false,
                    issues = dto.issues,
                    resolution = com.example.domain.model.ai.ImageResolution(dto.resolution_width, dto.resolution_height, (dto.resolution_width * dto.resolution_height / 1_000_000f), com.example.domain.model.ai.ResolutionQuality.values().firstOrNull { it.name == dto.resolution_quality } ?: com.example.domain.model.ai.ResolutionQuality.ACCEPTABLE)
                ))
            } else if (response.code() == 503 || response.code() == 501) {
                Result.success(defaultImageAnalysis())
            } else {
                Result.failure(IllegalStateException("vision_http_${response.code()}"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    override suspend fun detectDuplicateImage(imageUri1: android.net.Uri, imageUri2: android.net.Uri): Result<com.example.domain.repository.ai.DuplicateDetectionResult> {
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
