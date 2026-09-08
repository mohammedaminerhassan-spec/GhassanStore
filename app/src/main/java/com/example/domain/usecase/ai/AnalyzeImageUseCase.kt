package com.example.domain.usecase.ai

import android.net.Uri
import com.example.domain.model.ai.ImageAnalysis
import com.example.domain.repository.ai.DuplicateDetectionResult
import com.example.domain.repository.ai.FakeDetectionResult
import com.example.domain.repository.ai.VisionAiProvider
import com.example.domain.repository.ai.IVisionAiRepository
import javax.inject.Inject

class AnalyzeImageUseCase @Inject constructor(
    private val repository: IVisionAiRepository
) {
    suspend operator fun invoke(imageUri: Uri): Result<ImageAnalysis> =
        repository.analyzeImageFromUri(imageUri)

    suspend fun analyzeBase64(base64: String, mimeType: String = "image/jpeg"): Result<ImageAnalysis> =
        repository.analyzeImageFromBase64(base64, mimeType)

    suspend fun detectDuplicate(uri1: Uri, uri2: Uri): Result<DuplicateDetectionResult> =
        repository.detectDuplicateImage(uri1, uri2)

    suspend fun detectFake(imageUri: Uri): Result<FakeDetectionResult> =
        repository.detectFakeImage(imageUri)

    fun switchProvider(provider: VisionAiProvider) =
        repository.setActiveProvider(provider)

    fun getActiveProvider(): VisionAiProvider =
        repository.getActiveProvider()
}
