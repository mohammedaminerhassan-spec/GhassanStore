package com.example.domain.model.ai
data class ContentModerationResult(
    val isSafe: Boolean,
    val reason: String,
    val violations: List<String>,
    val generatedDescription: String,
    val confidenceScore: Float,
    val providerUnavailable: Boolean = false
)
