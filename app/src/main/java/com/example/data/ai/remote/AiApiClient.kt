package com.example.data.ai.remote

object AiApiClient {
    lateinit var service: AiApiService
    lateinit var authService: AuthApiService
    lateinit var moderation: AiContentModerationService
    lateinit var payPal: PayPalApiService

    fun init(
        apiService: AiApiService,
        authServiceApi: AuthApiService,
        moderationService: AiContentModerationService,
        payPalService: PayPalApiService
    ) {
        service = apiService
        authService = authServiceApi
        moderation = moderationService
        payPal = payPalService
    }

    suspend fun isBackendReachable(): Boolean {
        return try {
            val response = service.getHealth()
            response.isSuccessful
        } catch (e: Exception) {
            false
        }
    }
}
