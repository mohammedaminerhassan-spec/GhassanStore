package com.example.domain.repository.ai

import android.net.Uri
import com.example.domain.model.ai.ImageAnalysis

interface IVisionAiRepository {

    suspend fun analyzeImageFromUri(imageUri: Uri): Result<ImageAnalysis>

    suspend fun analyzeImageFromBase64(base64Image: String, mimeType: String = "image/jpeg"): Result<ImageAnalysis>

    suspend fun detectDuplicateImage(imageUri1: Uri, imageUri2: Uri): Result<DuplicateDetectionResult>

    suspend fun detectFakeImage(imageUri: Uri): Result<FakeDetectionResult>

    fun getActiveProvider(): VisionAiProvider

    fun setActiveProvider(provider: VisionAiProvider)
}

enum class VisionAiProvider {
    GEMINI_VISION,
    GROQ_VISION,
    OPENAI_VISION,
    OPENROUTER_VISION,
    LOCAL_VISION
}

data class DuplicateDetectionResult(
    val isDuplicate: Boolean,
    val similarityScore: Float,
    val confidence: Float
)

data class FakeDetectionResult(
    val isFake: Boolean,
    val hasWatermark: Boolean,
    val isStockPhoto: Boolean,
    val confidence: Float,
    val issues: List<String>
)
