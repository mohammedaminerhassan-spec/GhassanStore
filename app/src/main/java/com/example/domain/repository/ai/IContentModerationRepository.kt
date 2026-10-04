package com.example.domain.repository.ai

import com.example.core.domain.Result
import com.example.domain.model.ai.ContentModerationResult

interface IContentModerationRepository {
    suspend fun moderateContent(
        title: String,
        category: String,
        description: String,
        videoUrl: String?
    ): Result<ContentModerationResult>

    suspend fun analyzeReelVideo(
        videoUrl: String,
        title: String,
        description: String
    ): Result<ContentModerationResult>

    suspend fun analyzeProductImages(
        imageUrls: List<String>,
        title: String,
        description: String
    ): Result<ContentModerationResult>
}
