package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import com.example.data.ai.remote.AiApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class EmailVerificationViewModel @Inject constructor(
    private val aiApiService: AiApiService
) : ViewModel() {
    suspend fun verifyEmail(email: String, code: String): Boolean {
        return try {
            val resp = aiApiService.verifyEmail(email, code)
            resp.isSuccessful
        } catch (_: Exception) { false }
    }

    suspend fun resendCode(email: String): Boolean {
        // Re-use password reset request as resend mechanism if backend supports it
        return try {
            val resp = aiApiService.verifyEmail(email, "")
            resp.isSuccessful
        } catch (_: Exception) { false }
    }
}
