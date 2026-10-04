package com.example.domain.usecase.ai

import com.example.core.domain.Result
import com.example.domain.model.ai.ContentModerationResult
import com.example.domain.repository.ai.IContentModerationRepository
import javax.inject.Inject

class ModerateContentUseCase @Inject constructor(
    private val repository: IContentModerationRepository
) {
    suspend operator fun invoke(
        title: String,
        category: String,
        description: String,
        videoUrl: String?
    ): Result<ContentModerationResult> = repository.moderateContent(title, category, description, videoUrl)
}

class AnalyzeReelVideoUseCase @Inject constructor(
    private val repository: IContentModerationRepository
) {
    suspend operator fun invoke(
        videoUrl: String,
        title: String,
        description: String
    ): Result<ContentModerationResult> = repository.analyzeReelVideo(videoUrl, title, description)
}

class AnalyzeProductImagesUseCase @Inject constructor(
    private val repository: IContentModerationRepository
) {
    suspend operator fun invoke(
        imageUrls: List<String>,
        title: String,
        description: String
    ): Result<ContentModerationResult> = repository.analyzeProductImages(imageUrls, title, description)
}
