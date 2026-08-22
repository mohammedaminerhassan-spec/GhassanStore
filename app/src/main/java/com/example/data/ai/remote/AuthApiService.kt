package com.example.data.ai.remote

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

// ── DTOs (matching the C++ backend) ──────────────────────────────────────────

data class LoginRequestDto(val email: String, val password: String)

data class UserDto(
    val id: String = "",
    val email: String = "",
    val phone: String = "",
    val name: String = "",
    val avatar_url: String = "",
    val auth_provider: String = ""
)

data class LoginResponseDto(val token: String = "", val user: UserDto? = null)

data class RegisterRequestDto(val name: String = "", val email: String = "", val phone: String = "", val password: String = "")

data class RegisterResponseDto(val token: String? = null, val user: UserDto? = null)

data class GoogleLoginRequestDto(val id_token: String = "")

data class FacebookLoginRequestDto(val access_token: String = "")

data class EmailExistsResponseDto(val exists: Boolean = false)

data class PushRegisterRequestDto(val fcm_token: String = "", val platform: String = "android")

data class AgoraTokenRequestDto(val channel_name: String = "", val uid: Long = 0)

data class AgoraTokenResponseDto(
    val token: String = "",
    val app_id: String = "",
    val channel_name: String = "",
    val uid: Long = 0,
    val expires_in: Int = 0
)

data class CallCreateRequestDto(val callee_id: Long = 0, val call_type: String = "voice")

data class CallDto(
    val id: Long = 0,
    val channel: String = "",
    val call_type: String = "voice",
    val status: String = "",
    val caller_id: Long = 0,
    val callee_id: Long = 0
)

data class CallCreateResponseDto(val call: CallDto? = null)

data class CallRespondRequestDto(val action: String = "accept")

data class CallStatusResponseDto(val status: String = "")

data class CallsHistoryResponseDto(val calls: List<CallDto> = emptyList())

// ── Legacy DTOs (old endpoints kept for compatibility) ──────────────────────
data class RefreshTokenRequestDto(val refresh_token: String = "")
data class RefreshTokenResponseDto(val token: String = "", val refresh_token: String = "")
data class PasswordResetRequestDto(val email: String = "")
data class PasswordResetResponseDto(val message: String = "", val code: String = "")
data class VerifyResetCodeRequestDto(val email: String = "", val code: String = "")
data class ResetPasswordRequestDto(val email: String = "", val code: String = "", val new_password: String = "")
data class SubscriptionStatusDto(val premium: Boolean = false, val plan: String = "", val expires_at: String = "")

data class UpdateProfileRequestDto(
    val name: String? = null,
    val phone: String? = null,
    val avatar_uri: String? = null,
    val cover_uri: String? = null,
    val bio: String? = null
)

data class ChangePasswordRequestDto(val new_password: String = "")

interface AuthApiService {

    @POST("api/v1/auth/login")
    suspend fun login(@Body request: LoginRequestDto): Response<LoginResponseDto>

    @POST("api/v1/auth/register")
    suspend fun register(@Body request: RegisterRequestDto): Response<RegisterResponseDto>

    @POST("api/v1/auth/google")
    suspend fun googleLogin(@Body request: GoogleLoginRequestDto): Response<LoginResponseDto>

    @POST("api/v1/auth/facebook")
    suspend fun facebookLogin(@Body request: FacebookLoginRequestDto): Response<LoginResponseDto>

    @GET("api/v1/auth/me")
    suspend fun getMe(@Header("Authorization") auth: String): Response<UserDto>

    @PUT("api/v1/auth/me")
    suspend fun updateMe(@Header("Authorization") auth: String, @Body request: UpdateProfileRequestDto): Response<UserDto>

    @PUT("api/v1/auth/password")
    suspend fun changePassword(
        @Header("Authorization") auth: String?,
        @Body request: ChangePasswordRequestDto
    ): Response<Unit>

    @POST("api/v1/auth/logout")
    suspend fun logout(@Header("Authorization") auth: String): Response<Unit>

    @DELETE("api/v1/auth/account")
    suspend fun deleteAccount(): Response<Unit>

    @GET("api/v1/auth/check-email")
    suspend fun checkEmailExists(@Query("email") email: String): Response<EmailExistsResponseDto>

    @POST("api/v1/push/register")
    suspend fun registerPush(@Body request: PushRegisterRequestDto): Response<Unit>

    @POST("api/v1/agora/token")
    suspend fun agoraToken(@Body request: AgoraTokenRequestDto): Response<AgoraTokenResponseDto>

    @POST("api/v1/calls/call")
    suspend fun createCall(@Body request: CallCreateRequestDto): Response<CallCreateResponseDto>

    @POST("api/v1/calls/{id}/respond")
    suspend fun respondCall(@Path("id") callId: Long, @Body request: CallRespondRequestDto): Response<CallStatusResponseDto>

    @POST("api/v1/calls/{id}/end")
    suspend fun endCall(@Path("id") callId: Long): Response<CallStatusResponseDto>

    @GET("api/v1/calls/history")
    suspend fun callHistory(): Response<CallsHistoryResponseDto>

    // ── Old endpoints kept for compatibility (may return 404 on the new backend) ──
    @POST("api/v1/auth/refresh")
    suspend fun refreshToken(@Body request: RefreshTokenRequestDto): Response<RefreshTokenResponseDto>

    @POST("api/v1/auth/request-reset")
    suspend fun requestPasswordReset(@Body request: PasswordResetRequestDto): Response<PasswordResetResponseDto>

    @POST("api/v1/auth/verify-code")
    suspend fun verifyResetCode(@Body request: VerifyResetCodeRequestDto): Response<PasswordResetResponseDto>

    @POST("api/v1/auth/reset-password")
    suspend fun resetPassword(@Body request: ResetPasswordRequestDto): Response<PasswordResetResponseDto>

    @GET("api/v1/subscription/status")
    suspend fun getSubscriptionStatus(
        @Header("Authorization") auth: String,
        @Query("userId") userId: String
    ): Response<SubscriptionStatusDto>
}
