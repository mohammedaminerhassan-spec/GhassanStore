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
        // The current backend explicitly disables POST /api/v1/ai/vision/analyze
        // and returns 503 before parsing image bytes. Do not read an image into
        // an 8 MiB buffer and expand it to Base64 only to receive that response.
        return Result.failure(IllegalStateException("vision_analysis_unavailable"))
    }
    override suspend fun analyzeImageFromBase64(base64Image: String, mimeType: String): Result<com.example.domain.model.ai.ImageAnalysis> {
        // Keep this method fail-explicit too: an absent/non-authoritative
        // vision provider must never be reported as a neutral successful score.
        return Result.failure(IllegalStateException("vision_analysis_unavailable"))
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
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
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
}
