package com.example.data.ai.remote

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

// ── DTOs (matching the C++ backend) ──────────────────────────────────────────
// Backend returns user.id as a STRING (email or google-id), never a Long.
// Backend returns "avatar_uri" (not "avatar_url").

data class LoginRequestDto(
    @com.squareup.moshi.Json(name = "identifier") val identifier: String,
    @com.squareup.moshi.Json(name = "password") val password: String
)

data class UserDto(
    @com.squareup.moshi.Json(name = "id") val id: String = "",
    @com.squareup.moshi.Json(name = "email") val email: String = "",
    @com.squareup.moshi.Json(name = "phone") val phone: String = "",
    @com.squareup.moshi.Json(name = "name") val name: String = "",
    @com.squareup.moshi.Json(name = "avatar_uri") val avatarUri: String = "",
    @com.squareup.moshi.Json(name = "avatar_url") val avatarUrl: String = "",
    @com.squareup.moshi.Json(name = "auth_provider") val authProvider: String = "",
    @com.squareup.moshi.Json(name = "is_google_account") val isGoogleAccount: Boolean = false
) {
    val resolvedAvatar: String get() = avatarUri.ifBlank { avatarUrl }
}

data class LoginResponseDto(
    @com.squareup.moshi.Json(name = "token") val token: String = "",
    @com.squareup.moshi.Json(name = "refresh_token") val refreshToken: String = "",
    @com.squareup.moshi.Json(name = "user") val user: UserDto? = null
)

data class RegisterRequestDto(
    @com.squareup.moshi.Json(name = "name") val name: String = "",
    @com.squareup.moshi.Json(name = "email") val email: String = "",
    @com.squareup.moshi.Json(name = "phone") val phone: String = "",
    @com.squareup.moshi.Json(name = "password") val password: String = ""
)

data class RegisterResponseDto(
    @com.squareup.moshi.Json(name = "token") val token: String? = null,
    @com.squareup.moshi.Json(name = "refresh_token") val refreshToken: String? = null,
    @com.squareup.moshi.Json(name = "user") val user: UserDto? = null
)

data class GoogleLoginRequestDto(
    val id_token: String = "",
    // Optional client-known profile (server verifies identity from id_token;
    // these only backfill name/avatar for brand-new accounts).
    val email: String = "",
    val name: String = "",
    val avatar: String = ""
)

data class FacebookLoginRequestDto(val access_token: String = "")

// Firebase Facebook login: client signs in via Firebase Auth OAuthProvider
// (facebook.com) and sends the Firebase ID token. Backend must verify it
// against the Firebase project (Admin SDK) and issue the app JWT.
// NOTE: backend route does not exist yet — ShopRepository tries it first
// and falls back to legacy facebookLogin until the backend adds it.
data class FirebaseLoginRequestDto(val id_token: String = "")

data class EmailExistsResponseDto(val exists: Boolean = false)

data class PushRegisterRequestDto(val fcm_token: String = "", val platform: String = "android")

data class AgoraTokenRequestDto(
    @com.squareup.moshi.Json(name = "channel") val channel: String = "",
    @com.squareup.moshi.Json(name = "channel_name") val channel_name: String = "",
    @com.squareup.moshi.Json(name = "uid") val uid: Long = 0
) {
    constructor(channelName: String, uid: Long = 0) : this(channel = channelName, channel_name = channelName, uid = uid)
}

data class AgoraTokenResponseDto(
    val token: String = "",
    val app_id: String = "",
    val channel_name: String = "",
    val uid: Long = 0,
    val expires_in: Int = 0
)

data class CallCreateRequestDto(val callee_id: String = "", val call_type: String = "voice")

data class CallDto(
    val id: Long = 0,
    val channel: String = "",
    val call_type: String = "voice",
    val status: String = "",
    val caller_id: String = "",
    val callee_id: String = ""
)

data class CallCreateResponseDto(val call: CallDto? = null)

data class CallRespondRequestDto(val action: String = "accept")

data class CallStatusResponseDto(val status: String = "")

data class CallsHistoryResponseDto(val calls: List<CallDto> = emptyList())

// ── Legacy DTOs (old endpoints kept for compatibility) ──────────────────────
data class RefreshTokenRequestDto(val refresh_token: String = "")
data class LogoutRequestDto(val refresh_token: String = "")
data class RefreshTokenResponseDto(val token: String = "", val refresh_token: String = "")
data class PasswordResetRequestDto(val email: String = "")
data class PasswordResetResponseDto(val message: String = "", val code: String = "")
data class VerifyResetCodeRequestDto(val email: String = "", val code: String = "")
data class ResetPasswordRequestDto(val email: String = "", val code: String = "", val new_password: String = "")
data class SubscriptionStatusDto(val premium: Boolean = false, val plan: String = "", val expires_at: String = "")

interface AuthApiService {

    @POST("api/v1/auth/login")
    suspend fun login(@Body request: LoginRequestDto): Response<LoginResponseDto>

    @POST("api/v1/auth/register")
    suspend fun register(@Body request: RegisterRequestDto): Response<RegisterResponseDto>

    @POST("api/v1/auth/google-login")
    suspend fun googleLogin(@Body request: GoogleLoginRequestDto): Response<LoginResponseDto>

    @POST("api/v1/auth/facebook-login")
    suspend fun facebookLogin(@Body request: FacebookLoginRequestDto): Response<LoginResponseDto>

    @POST("api/v1/auth/firebase-login")
    suspend fun firebaseLogin(@Body request: FirebaseLoginRequestDto): Response<LoginResponseDto>

    @GET("api/v1/auth/me")
    suspend fun getMe(@Header("Authorization") auth: String): Response<LoginResponseDto>

    @POST("api/v1/auth/logout")
    suspend fun logout(
        @Header("Authorization") auth: String,
        @Body request: LogoutRequestDto = LogoutRequestDto()
    ): Response<Unit>

    @DELETE("api/v1/auth/account")
    suspend fun deleteAccount(): Response<Unit>

    @GET("api/v1/auth/check-email")
    suspend fun checkEmailExists(@Query("email") email: String): Response<EmailExistsResponseDto>

    @POST("api/v1/auth/push/register")
    suspend fun registerPush(@Body request: PushRegisterRequestDto): Response<Unit>

    @POST("api/v1/agora/token")
    suspend fun agoraToken(@Body request: AgoraTokenRequestDto): Response<AgoraTokenResponseDto>

    @POST("api/v1/calls/initiate")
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

    @POST("api/v1/auth/request-password-reset")
    suspend fun requestPasswordReset(@Body request: PasswordResetRequestDto): Response<PasswordResetResponseDto>

    @POST("api/v1/auth/verify-reset-code")
    suspend fun verifyResetCode(@Body request: VerifyResetCodeRequestDto): Response<PasswordResetResponseDto>

    @POST("api/v1/auth/reset-password")
    suspend fun resetPassword(@Body request: ResetPasswordRequestDto): Response<PasswordResetResponseDto>

    @GET("api/v1/payments/subscription/status")
    suspend fun getSubscriptionStatus(): Response<com.example.data.ai.dto.SubscriptionStatusResponse>
}
