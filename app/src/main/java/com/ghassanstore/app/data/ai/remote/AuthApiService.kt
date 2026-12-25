package com.ghassanstore.app.data.ai.remote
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
@JsonClass(generateAdapter = true)
data class MeResponseDto(
    @Json(name = "user") val user: UserDto? = null
)

@JsonClass(generateAdapter = true)
data class LogoutRequestDto(
    @Json(name = "refresh_token") val refresh_token: String = "",
    @Json(name = "push_token") val push_token: String = ""
)

@JsonClass(generateAdapter = true)
data class DeleteAccountRequestDto(
    @Json(name = "password") val password: String? = null,
    @Json(name = "refresh_token") val refreshToken: String? = null
)

@JsonClass(generateAdapter = true)
data class PasswordResetRequestDto(
    @Json(name = "email") val email: String = ""
)

@JsonClass(generateAdapter = true)
data class PasswordResetResponseDto(
    @Json(name = "message") val message: String = "",
    @Json(name = "code") val code: String = "",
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
    @Json(name = "store_response_time") val storeResponseTime: String? = null,
    @Json(name = "store_payment_info") val storePaymentInfo: String? = null
)

@JsonClass(generateAdapter = true)
data class ActivateProfessionalModeResponseDto(
    @Json(name = "ok") val ok: Boolean = false,
    @Json(name = "user") val user: UserDto? = null
)

@JsonClass(generateAdapter = true)
data class IceServerDto(
    @Json(name = "urls") val urls: List<String> = emptyList(),
    @Json(name = "username") val username: String? = null,
    @Json(name = "credential") val credential: String? = null
)

@JsonClass(generateAdapter = true)
data class IceServersResponseDto(
    @Json(name = "iceServers") val iceServers: List<IceServerDto> = emptyList()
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
    @POST("api/v1/auth/professional-mode/deactivate")
    suspend fun deactivateProfessionalMode(): Response<ActivateProfessionalModeResponseDto>
    @PUT("api/v1/auth/profile")
    suspend fun updateProfile(@Body request: UpdateProfileRequestDto): Response<ActivateProfessionalModeResponseDto>
    @POST("api/v1/auth/logout")
    suspend fun logout(
        @Header("Authorization") auth: String,
        @Body request: LogoutRequestDto = LogoutRequestDto()
    ): Response<Unit>
    @HTTP(method = "DELETE", path = "api/v1/auth/account", hasBody = true)
    suspend fun deleteAccount(@Body request: DeleteAccountRequestDto): Response<Unit>
    @GET("api/v1/auth/check-email")
    suspend fun checkEmailExists(@Query("email") email: String): Response<EmailExistsResponseDto>
    @POST("api/v1/auth/push/register")
    suspend fun registerPush(@Body request: PushRegisterRequestDto): Response<Unit>
    @POST("api/v1/calls/initiate")
    suspend fun createCall(@Body request: CallCreateRequestDto): Response<CallCreateResponseDto>
    @POST("api/v1/calls/{id}/respond")
    suspend fun respondCall(@Path("id") callId: Long, @Body request: CallRespondRequestDto): Response<CallStatusResponseDto>
    @POST("api/v1/calls/{id}/end")
    suspend fun endCall(@Path("id") callId: Long): Response<CallStatusResponseDto>
    @GET("api/v1/calls/ice-servers")
    suspend fun getIceServers(): Response<IceServersResponseDto>
    @POST("api/v1/auth/request-password-reset")
    suspend fun requestPasswordReset(@Body request: PasswordResetRequestDto): Response<PasswordResetResponseDto>
    @POST("api/v1/auth/verify-reset-code")
    suspend fun verifyResetCode(@Body request: VerifyResetCodeRequestDto): Response<PasswordResetResponseDto>
    @POST("api/v1/auth/reset-password")
    suspend fun resetPassword(@Body request: ResetPasswordRequestDto): Response<PasswordResetResponseDto>
    @GET("api/v1/payments/subscription/status")
    suspend fun getSubscriptionStatus(): Response<com.ghassanstore.app.data.ai.dto.SubscriptionStatusResponse>
}
