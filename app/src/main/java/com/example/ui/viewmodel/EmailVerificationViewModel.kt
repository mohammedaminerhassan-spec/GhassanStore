package com.example.ui.viewmodel
import androidx.lifecycle.ViewModel
import com.example.data.ai.dto.VerifyEmailRequestDto
import com.example.data.ai.remote.AiApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
@HiltViewModel
class EmailVerificationViewModel @Inject constructor(
    private val aiApiService: AiApiService
) : ViewModel() {
    suspend fun verifyEmail(email: String, code: String): Boolean {
        return try {
            val resp = aiApiService.verifyEmail(VerifyEmailRequestDto(email, code))
            resp.isSuccessful
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
    }
    suspend fun resendCode(email: String): Boolean {
        // By design: the backend treats an empty code on /verify-email as a
        // resend request (AuthController::verifyEmail queues a fresh code).
        return try {
            val resp = aiApiService.verifyEmail(VerifyEmailRequestDto(email, ""))
            resp.isSuccessful
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
    }
}
