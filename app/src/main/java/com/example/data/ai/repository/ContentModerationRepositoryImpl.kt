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
                    isSafe = dto.is_safe,
                    reason = dto.reason,
                    violations = dto.violations,
                    generatedDescription = dto.generated_description,
                    confidenceScore = dto.confidence_score
                ))
            } ?: Result.Error(AppError.Unknown(Exception("Empty response")))
        } else {
            Result.Error(AppError.Unknown(Exception("Moderation failed: ${response.code()}")))
        }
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
                Result.Success(ContentModerationResult(
                    isSafe = dto.is_safe,
                    reason = dto.reason,
                    violations = dto.violations,
                    generatedDescription = dto.generated_description,
                    confidenceScore = dto.confidence_score
                ))
            } ?: Result.Error(AppError.Unknown(Exception("Empty response")))
        } else {
            Result.Error(AppError.Unknown(Exception("Image analysis failed: ${response.code()}")))
        }
    } catch (e: Exception) {
        Result.Error(AppError.Unknown(e))
    }
}
