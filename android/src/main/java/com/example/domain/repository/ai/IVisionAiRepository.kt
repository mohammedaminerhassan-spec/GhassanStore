package com.example.domain.repository.ai

import android.net.Uri
import com.example.domain.model.ai.ImageAnalysis

// ══════════════════════════════════════════════════════════
// VISION AI REPOSITORY INTERFACE
// Strategy pattern: supports Gemini, Groq, OpenAI, Local
// without changing application architecture.
// ══════════════════════════════════════════════════════════

interface IVisionAiRepository {

    /**
     * Analyze a product image from a URI (local or remote).
     * Returns detailed image quality metrics.
     */
    suspend fun analyzeImageFromUri(imageUri: Uri): Result<ImageAnalysis>

    /**
     * Analyze a product image from a Base64-encoded string.
     * Used when image is already loaded in memory.
     */
    suspend fun analyzeImageFromBase64(base64Image: String, mimeType: String = "image/jpeg"): Result<ImageAnalysis>

    /**
     * Compare two images and determine if they are duplicates.
     */
    suspend fun detectDuplicateImage(imageUri1: Uri, imageUri2: Uri): Result<DuplicateDetectionResult>

    /**
     * Detect if an image appears to be fake, stolen, or watermarked.
     */
    suspend fun detectFakeImage(imageUri: Uri): Result<FakeDetectionResult>

    /**
     * Get the currently active Vision AI provider.
     */
    fun getActiveProvider(): VisionAiProvider

    /**
     * Switch the Vision AI provider at runtime.
     */
    fun setActiveProvider(provider: VisionAiProvider)
}

// ── Vision AI Provider Strategy ──────────────────────────

enum class VisionAiProvider {
    GEMINI_VISION,          // Google Gemini Vision API (default)
    GROQ_VISION,            // Groq Vision API (fast, fallback)
    OPENAI_VISION,          // OpenAI GPT-4 Vision (future)
    OPENROUTER_VISION,      // OpenRouter proxy (future)
    LOCAL_VISION            // On-device TFLite model (future)
}

data class DuplicateDetectionResult(
    val isDuplicate: Boolean,
    val similarityScore: Float,     // 0.0..1.0 (1.0 = identical)
    val confidence: Float
)

data class FakeDetectionResult(
    val isFake: Boolean,
    val hasWatermark: Boolean,
    val isStockPhoto: Boolean,
    val confidence: Float,
    val issues: List<String>
)
