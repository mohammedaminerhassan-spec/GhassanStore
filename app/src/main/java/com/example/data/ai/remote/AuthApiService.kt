package com.example.data.ai.remote
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.HTTP
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class LoginRequestDto(
    @Json(name = "identifier") val identifier: String,
    @Json(name = "password") val password: String
)

@JsonClass(generateAdapter = true)
data class UserDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "email") val email: String = "",
    @Json(name = "phone") val phone: String = "",
    @Json(name = "name") val name: String = "",
    @Json(name = "avatar_uri") val avatarUri: String = "",
    @Json(name = "avatar_url") val avatarUrl: String = "",
    @Json(name = "cover_uri") val coverUri: String = "",
    @Json(name = "auth_provider") val authProvider: String = "",
    @Json(name = "is_google_account") val isGoogleAccount: Boolean = false,
    @Json(name = "is_verified") val isVerified: Boolean = false,
    @Json(name = "has_subscription") val hasSubscription: Boolean = false,
    @Json(name = "is_banned") val isBanned: Boolean = false,
    @Json(name = "account_type") val accountType: String = "personal",
    @Json(name = "store_description") val storeDescription: String = "",
    @Json(name = "store_address") val storeAddress: String = "",
    @Json(name = "store_response_time") val storeResponseTime: String = "",
    @Json(name = "store_payment_info") val storePaymentInfo: String = ""
) {
    val resolvedAvatar: String get() = avatarUri.ifBlank { avatarUrl }
}

@JsonClass(generateAdapter = true)
data class LoginResponseDto(
    @Json(name = "token") val token: String = "",
    @Json(name = "refresh_token") val refreshToken: String = "",
    @Json(name = "user") val user: UserDto? = null
)

@JsonClass(generateAdapter = true)
data class RegisterRequestDto(
    @Json(name = "name") val name: String = "",
    @Json(name = "email") val email: String = "",
    @Json(name = "phone") val phone: String = "",
    @Json(name = "password") val password: String = ""
)

@JsonClass(generateAdapter = true)
data class RegisterResponseDto(
    @Json(name = "token") val token: String? = null,
    @Json(name = "refresh_token") val refreshToken: String? = null,
    @Json(name = "user") val user: UserDto? = null
)

@JsonClass(generateAdapter = true)
data class GoogleLoginRequestDto(
    @Json(name = "id_token") val id_token: String = "",
    @Json(name = "email") val email: String = "",
    @Json(name = "name") val name: String = "",
    @Json(name = "avatar") val avatar: String = ""
)

@JsonClass(generateAdapter = true)
data class FirebaseLoginRequestDto(
    @Json(name = "id_token") val id_token: String = ""
)

@JsonClass(generateAdapter = true)
data class EmailExistsResponseDto(
    @Json(name = "exists") val exists: Boolean = false
)

@JsonClass(generateAdapter = true)
data class PushRegisterRequestDto(
    @Json(name = "fcm_token") val fcm_token: String = "",
    @Json(name = "platform") val platform: String = "android"
)

@JsonClass(generateAdapter = true)
data class AgoraTokenRequestDto(
    @Json(name = "channel") val channel: String = "",
    @Json(name = "channel_name") val channel_name: String = "",
    // M-8: DEPRECATED wire field. The backend derives the RTC uid from
    // the authenticated user and ignores this value; kept only for wire
    // compatibility (CallRepository always sends 0). Do not read it back
    // as the join uid — AgoraTokenResponseDto.uid is authoritative.
    @Json(name = "uid") val uid: Long = 0
) {
    constructor(channelName: String, uid: Long = 0) : this(channel = channelName, channel_name = channelName, uid = uid)
}

@JsonClass(generateAdapter = true)
data class AgoraTokenResponseDto(
    @Json(name = "token") val token: String = "",
    @Json(name = "app_id") val app_id: String = "",
    @Json(name = "channel_name") val channel_name: String = "",
    @Json(name = "uid") val uid: Long = 0,
    @Json(name = "expires_in") val expires_in: Int = 0
)

@JsonClass(generateAdapter = true)
data class CallCreateRequestDto(
    @Json(name = "callee_id") val callee_id: String = "",
    @Json(name = "call_type") val call_type: String = "voice"
)

@JsonClass(generateAdapter = true)
data class CallDto(
    @Json(name = "id") val id: Long = 0,
    @Json(name = "channel") val channel: String = "",
    @Json(name = "call_type") val call_type: String = "voice",
    @Json(name = "status") val status: String = "",
    @Json(name = "caller_id") val caller_id: String = "",
    @Json(name = "callee_id") val callee_id: String = ""
)

@JsonClass(generateAdapter = true)
data class CallCreateResponseDto(
    @Json(name = "call") val call: CallDto? = null
)

@JsonClass(generateAdapter = true)
data class CallRespondRequestDto(
    @Json(name = "action") val action: String = "accept"
)

@JsonClass(generateAdapter = true)
data class CallStatusResponseDto(
    @Json(name = "status") val status: String = ""
)

// GET /auth/me returns {"user": {...}} only (no token fields by design);
// typing it as LoginResponseDto invited accidental token reliance.
@JsonClass(generateAdapter = true)
data class MeResponseDto(
    @Json(name = "user") val user: UserDto? = null
)

@JsonClass(generateAdapter = true)
data class RefreshTokenRequestDto(
    @Json(name = "refresh_token") val refresh_token: String = ""
)

@JsonClass(generateAdapter = true)
data class LogoutRequestDto(
    @Json(name = "refresh_token") val refresh_token: String = "",
    @Json(name = "push_token") val push_token: String = ""
)

@JsonClass(generateAdapter = true)
data class DeleteAccountRequestDto(
    @Json(name = "password") val password: String? = null
)

@JsonClass(generateAdapter = true)
data class RefreshTokenResponseDto(
    @Json(name = "token") val token: String = "",
    @Json(name = "refresh_token") val refresh_token: String = ""
)

@JsonClass(generateAdapter = true)
data class PasswordResetRequestDto(
    @Json(name = "email") val email: String = ""
)

@JsonClass(generateAdapter = true)
data class PasswordResetResponseDto(
    @Json(name = "message") val message: String = "",
    @Json(name = "code") val code: String = "",
    // verify-reset-code returns {valid:true}; reset-password returns
    // {message, ok:true}. Without these the verify step was indistinguishable
    // from a failed call (message/code both empty).
    @Json(name = "valid") val valid: Boolean = false,
    @Json(name = "ok") val ok: Boolean = false
)

@JsonClass(generateAdapter = true)
data class VerifyResetCodeRequestDto(
    @Json(name = "email") val email: String = "",
    @Json(name = "code") val code: String = ""
)

@JsonClass(generateAdapter = true)
data class ResetPasswordRequestDto(
    @Json(name = "email") val email: String = "",
    @Json(name = "code") val code: String = "",
    @Json(name = "new_password") val new_password: String = ""
)

@JsonClass(generateAdapter = true)
data class ActivateProfessionalModeRequestDto(
    @Json(name = "store_name") val storeName: String,
    @Json(name = "store_description") val storeDescription: String = "",
    @Json(name = "store_address") val storeAddress: String = "",
    @Json(name = "avatar_uri") val avatarUri: String = "",
    @Json(name = "cover_uri") val coverUri: String = ""
)

@JsonClass(generateAdapter = true)
data class UpdateProfileRequestDto(
    @Json(name = "name") val name: String,
    @Json(name = "phone") val phone: String = "",
    @Json(name = "avatar_uri") val avatarUri: String = "",
    @Json(name = "cover_uri") val coverUri: String = "",
    // Nullable: null = leave unchanged on the server (backend null-guards
    // store info), non-null (including "") = set/clear explicitly.
    @Json(name = "store_response_time") val storeResponseTime: String? = null,
    @Json(name = "store_payment_info") val storePaymentInfo: String? = null
)

@JsonClass(generateAdapter = true)
data class ActivateProfessionalModeResponseDto(
    @Json(name = "ok") val ok: Boolean = false,
    @Json(name = "user") val user: UserDto? = null
)

interface AuthApiService {
    @POST("api/v1/auth/login")
    suspend fun login(@Body request: LoginRequestDto): Response<LoginResponseDto>
    @POST("api/v1/auth/register")
    suspend fun register(@Body request: RegisterRequestDto): Response<RegisterResponseDto>
    @POST("api/v1/auth/google-login")
    suspend fun googleLogin(@Body request: GoogleLoginRequestDto): Response<LoginResponseDto>
    @POST("api/v1/auth/firebase-login")
    suspend fun firebaseLogin(@Body request: FirebaseLoginRequestDto): Response<LoginResponseDto>
    @GET("api/v1/auth/me")
    suspend fun getMe(@Header("Authorization") auth: String): Response<MeResponseDto>
    @POST("api/v1/auth/professional-mode")
    suspend fun activateProfessionalMode(@Body request: ActivateProfessionalModeRequestDto): Response<ActivateProfessionalModeResponseDto>
    @PUT("api/v1/auth/profile")
    suspend fun updateProfile(@Body request: UpdateProfileRequestDto): Response<ActivateProfessionalModeResponseDto>
    @POST("api/v1/auth/logout")
    suspend fun logout(
        @Header("Authorization") auth: String,
        @Body request: LogoutRequestDto = LogoutRequestDto()
    ): Response<Unit>
    // DELETE with a body: password step-up for password accounts (the
    // backend ignores it for social-only accounts without a password hash).
    @HTTP(method = "DELETE", path = "api/v1/auth/account", hasBody = true)
    suspend fun deleteAccount(@Body request: DeleteAccountRequestDto): Response<Unit>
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
