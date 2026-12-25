package com.ghassanstore.app.ui.viewmodel
import androidx.lifecycle.ViewModel
import com.ghassanstore.app.data.ai.dto.VerifyEmailRequestDto
import com.ghassanstore.app.data.ai.remote.AiApiService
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
        return try {
            val resp = aiApiService.requestEmailVerification(
                com.ghassanstore.app.data.ai.dto.RequestEmailVerificationRequestDto(email)
            )
            resp.isSuccessful
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
    }
}
