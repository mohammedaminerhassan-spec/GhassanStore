package com.example.data.ai.repository
import com.example.core.domain.AppError
import com.example.core.domain.Result
import com.example.data.ai.remote.AiContentModerationService
import com.example.data.ai.remote.ContentModerationRequest
import com.example.data.ai.remote.ImageAnalysisRequest
import com.example.domain.model.ai.ContentModerationResult
import com.example.domain.repository.ai.IContentModerationRepository
import javax.inject.Inject
class ContentModerationRepositoryImpl @Inject constructor(
    private val apiService: AiContentModerationService
) : IContentModerationRepository {
    override suspend fun moderateContent(
        title: String,
        category: String,
        description: String,
        videoUrl: String?
    ): Result<ContentModerationResult> = try {
        val request = ContentModerationRequest(
            title = title,
            category = category,
            description = description,
            video_url = videoUrl
        )
        val response = apiService.moderateContent(request)
        if (response.isSuccessful) {
            response.body()?.let { dto ->
                Result.Success(ContentModerationResult(
                    // The backend signals a provider outage with
                    // evaluated=false / verdict="unavailable" (is_safe defaults
                    // to true in the DTO). Dropping that flag turned an outage
                    // into a "safe" verdict, so fail closed here.
                    isSafe = dto.is_safe && !dto.providerUnavailable,
                    reason = dto.reason,
                    violations = dto.violations,
                    generatedDescription = dto.generated_description,
                    confidenceScore = dto.confidence_score
                ))
            } ?: Result.Error(AppError.Unknown(Exception("Empty response")))
        } else {
            Result.Error(AppError.Unknown(Exception("Moderation failed: ${response.code()}")))
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(AppError.Unknown(e))
    }
    override suspend fun analyzeReelVideo(
        videoUrl: String,
        title: String,
        description: String
    ): Result<ContentModerationResult> = moderateContent(title, "reel", description, videoUrl)
    override suspend fun analyzeProductImages(
        imageUrls: List<String>,
        title: String,
        description: String
    ): Result<ContentModerationResult> = try {
        val request = ImageAnalysisRequest(
            image_urls = imageUrls,
            title = title,
            description = description
        )
        val response = apiService.analyzeProductImages(request)
        if (response.isSuccessful) {
            response.body()?.let { dto ->
                val violations = buildList {
                    addAll(dto.violations)
                    if (!dto.imagesAnalyzed && dto.imageCount > 0) {
                        add("الصور لم يتم فحصها: التحليل متوفر للنص فقط")
                    }
                }
                Result.Success(ContentModerationResult(
                    isSafe = dto.is_safe && (dto.imageCount == 0 || dto.imagesAnalyzed),
                    reason = if (dto.imagesAnalyzed || dto.imageCount == 0) dto.reason else (dto.reason.ifBlank { "تحليل الصور غير متاح" }),
                    violations = violations,
                    generatedDescription = dto.generated_description,
                    confidenceScore = if (dto.imagesAnalyzed) dto.confidence_score else 0f
                ))
            } ?: Result.Error(AppError.Unknown(Exception("Empty response")))
        } else {
            Result.Error(AppError.Unknown(Exception("Image analysis failed: ${response.code()}")))
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(AppError.Unknown(e))
    }
}
