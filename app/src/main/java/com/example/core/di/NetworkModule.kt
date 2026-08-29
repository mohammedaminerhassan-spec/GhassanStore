package com.example.core.di

import android.content.Context
import com.example.data.ai.remote.AiApiClient
import com.example.data.ai.remote.AiApiService
import com.example.data.ai.remote.AiContentModerationService
import com.example.data.ai.remote.AuthApiService
import com.example.data.ai.remote.PayPalApiService
import com.example.core.security.SecureStorage
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import com.example.BuildConfig
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideBaseUrl(): String {
        return BuildConfig.BASE_URL
    }

    @Provides
    @Singleton
    fun provideMoshi(): Moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    @Provides
    @Singleton
    fun provideOkHttpClient(secureStorage: SecureStorage): OkHttpClient {
        val loggingInterceptor = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BODY else HttpLoggingInterceptor.Level.NONE
            redactHeader("Authorization")
        }
        return OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(loggingInterceptor)
            .addInterceptor { chain ->
                val original = chain.request()
                // Don't add auth to login/register/health to avoid 401 loops
                val path = original.url.encodedPath
                val isPublic = path.contains("/auth/login") || path.contains("/auth/register") || path.contains("/auth/google-login") || path.contains("/auth/facebook-login") || path.contains("/health") || path.contains("/auth/check-email")
                val token = if (!isPublic) secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN) else null
                val builder = original.newBuilder()
                    .header("X-App-Version", BuildConfig.VERSION_NAME)
                    .header("X-Platform", "android")
                    .header("Accept", "application/json")
                if (!token.isNullOrBlank()) {
                    builder.header("Authorization", "Bearer $token")
                }
                // auto retry on 401 with refresh
                var response = chain.proceed(builder.build())
                if (response.code == 401 && !isPublic && !token.isNullOrBlank()) {
                    response.close()
                    val refresh = secureStorage.getString(SecureStorage.KEY_REFRESH_TOKEN)
                    if (!refresh.isNullOrBlank()) {
                        // synchronous refresh attempt (best effort)
                        try {
                            val refreshReq = original.newBuilder()
                                .url(BuildConfig.BASE_URL + "api/v1/auth/refresh")
                                .post("{\"refresh_token\":\"$refresh\"}".toRequestBody("application/json".toMediaType()))
                                .header("Authorization", "Bearer $token")
                                .build()
                            val refreshResp = chain.proceed(refreshReq)
                            if (refreshResp.isSuccessful) {
                                val body = refreshResp.body?.string() ?: ""
                                refreshResp.close()
                                // parse token
                                val newToken = try { org.json.JSONObject(body).optString("token","") } catch(_:Exception){""}
                                if (newToken.isNotBlank()) {
                                    secureStorage.putString(SecureStorage.KEY_AUTH_TOKEN, newToken)
                                    val retryReq = original.newBuilder().header("Authorization", "Bearer $newToken").build()
                                    return@addInterceptor chain.proceed(retryReq)
                                }
                            } else refreshResp.close()
                        } catch(_:Exception){}
                    }
                    // if refresh failed, return original 401
                    val retryBuilder = original.newBuilder().header("Authorization", "Bearer $token").build()
                    return@addInterceptor chain.proceed(retryBuilder)
                }
                response
            }
            .build()
    }

    @Provides
    @Singleton
    @Named("ws_client")
    fun provideWsOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }

    @Provides
    @Singleton
    fun provideRetrofit(
        okHttpClient: OkHttpClient,
        moshi: Moshi,
        baseUrl: String,
        @ApplicationContext context: Context
    ): Retrofit {
        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
    }

    @Provides
    @Singleton
    fun provideAiApiService(retrofit: Retrofit): AiApiService = retrofit.create(AiApiService::class.java)

    @Provides
    @Singleton
    fun provideAuthApiService(retrofit: Retrofit): AuthApiService = retrofit.create(AuthApiService::class.java)

    @Provides
    @Singleton
    fun provideAiContentModerationService(retrofit: Retrofit): AiContentModerationService = retrofit.create(AiContentModerationService::class.java)

    @Provides
    @Singleton
    fun providePayPalApiService(retrofit: Retrofit): PayPalApiService = retrofit.create(PayPalApiService::class.java)

    @Provides
    @Singleton
    fun provideAiApiClient(
        aiApiService: AiApiService,
        authApiService: AuthApiService,
        moderationService: AiContentModerationService,
        payPalService: PayPalApiService
    ): AiApiClient {
        AiApiClient.init(aiApiService, authApiService, moderationService, payPalService)
        return AiApiClient
    }
}