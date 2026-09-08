package com.example.core.di

import android.content.Context
import com.example.data.ai.remote.AiApiService
import com.example.data.ai.remote.AiContentModerationService
import com.example.data.ai.remote.AuthApiService
import com.example.data.ai.remote.PayPalApiService
import com.example.core.security.SecureStorage
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import com.example.BuildConfig
import org.json.JSONObject
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Authenticator
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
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
        .add(FlexibleStringAdapter())
        .add(FlexibleLongAdapter())
        .add(KotlinJsonAdapterFactory())
        .build()

    // Single-flight mutex for token refresh — prevents concurrent 401s from firing N refresh calls
    @Provides
    @Singleton
    fun provideRefreshMutex(): Mutex = Mutex()

    // Refresh-only client without authenticator/interceptor to avoid infinite loops
    @Provides
    @Singleton
    @Named("refresh_client")
    fun provideRefreshClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun provideAuthenticator(
        secureStorage: SecureStorage,
        @Named("refresh_client") refreshClient: OkHttpClient,
        refreshMutex: Mutex
    ): Authenticator = Authenticator { _: Route?, response: Response ->
        // Prevent infinite retry loops — only retry once per call
        if (responseCount(response) >= 2) return@Authenticator null
        val original = response.request
        val path = original.url.encodedPath
        if (isPublicPath(path)) return@Authenticator null

        // If Authorization header wasn't sent, don't try to refresh
        val sentToken = original.header("Authorization")?.removePrefix("Bearer ")?.trim()
        if (sentToken.isNullOrBlank()) return@Authenticator null

        // Single-flight refresh — runBlocking because Authenticator is synchronous on OkHttp thread
        return@Authenticator runBlocking {
            refreshMutex.withLock {
                // Check if another thread already refreshed the token while we waited
                val currentToken = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
                if (currentToken != null && currentToken != sentToken && currentToken.isNotBlank()) {
                    // Another thread refreshed successfully — retry with new token
                    return@runBlocking original.newBuilder()
                        .header("Authorization", "Bearer $currentToken")
                        .build()
                }

                val refreshToken = secureStorage.getString(SecureStorage.KEY_REFRESH_TOKEN)
                if (refreshToken.isNullOrBlank()) return@runBlocking null

                try {
                    val refreshJson = JSONObject().apply { put("refresh_token", refreshToken) }.toString()
                    val refreshReq = Request.Builder()
                        .url(BuildConfig.BASE_URL.trimEnd('/') + "/api/v1/auth/refresh")
                        .post(refreshJson.toRequestBody("application/json".toMediaType()))
                        .header("Accept", "application/json")
                        .header("X-App-Version", BuildConfig.VERSION_NAME)
                        .header("X-Platform", "android")
                        .apply { if (BuildConfig.DEBUG) addHeader("ngrok-skip-browser-warning", "true") }
                        .build()

                    refreshClient.newCall(refreshReq).execute().use { refreshResp ->
                        if (!refreshResp.isSuccessful) return@runBlocking null
                        val body = refreshResp.body?.string() ?: return@runBlocking null
                        val newToken = try {
                            JSONObject(body).optString("token", "").ifBlank {
                                JSONObject(body).optString("access_token", "")
                            }
                        } catch (_: Exception) { "" }
                        if (newToken.isBlank()) return@runBlocking null

                        secureStorage.putString(SecureStorage.KEY_AUTH_TOKEN, newToken)
                        // Also update refresh token if backend rotated it
                        try {
                            val newRefresh = JSONObject(body).optString("refresh_token", "")
                            if (newRefresh.isNotBlank()) {
                                secureStorage.putString(SecureStorage.KEY_REFRESH_TOKEN, newRefresh)
                            }
                        } catch (_: Exception) {}

                        original.newBuilder()
                            .header("Authorization", "Bearer $newToken")
                            .build()
                    }
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }

    private fun isPublicPath(path: String): Boolean {
        // Exact segment matching — avoids false positives like /products?auth/login
        return path.endsWith("/auth/login") ||
            path.endsWith("/auth/register") ||
            path.endsWith("/auth/google-login") ||
            path.endsWith("/auth/facebook-login") ||
            path.endsWith("/auth/firebase-login") ||
            path.endsWith("/auth/refresh") ||
            path.endsWith("/auth/check-email") ||
            path.endsWith("/auth/verify-email") ||
            path.endsWith("/auth/request-password-reset") ||
            path.endsWith("/auth/verify-reset-code") ||
            path.endsWith("/auth/reset-password") ||
            path.endsWith("/health") ||
            path.contains("/health/")
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(
        secureStorage: SecureStorage,
        authenticator: Authenticator
    ): OkHttpClient {
        // Senior fix: BODY logging ينسخ كل response (JSON 50KB + images) في RAM مرتين -> OOM سريع
        // HEADERS يكفي لتصحيح بدون نسخ الجسم
        val loggingInterceptor = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.HEADERS else HttpLoggingInterceptor.Level.NONE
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
                val path = original.url.encodedPath
                val isPublic = isPublicPath(path)
                val token = if (!isPublic) secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN) else null
                val builder = original.newBuilder()
                    .header("X-App-Version", BuildConfig.VERSION_NAME)
                    .header("X-Platform", "android")
                    .header("Accept", "application/json")
                    .apply { if (BuildConfig.DEBUG) addHeader("ngrok-skip-browser-warning", "true") }
                    // Correlation: backend echoes X-Request-ID on every response.
                    // Quote it in bug reports to join client logs ↔ server logs.
                    .header("X-Correlation-ID", java.util.UUID.randomUUID().toString())
                if (!token.isNullOrBlank()) {
                    builder.header("Authorization", "Bearer $token")
                }
                chain.proceed(builder.build())
            }
            .authenticator(authenticator)
            .build()
    }

    @Provides
    @Singleton
    @Named("ws_client")
    fun provideWsOkHttpClient(): OkHttpClient {
        // Senior fix: WebSocket needs infinite read timeout + frequent ping; 30s timeout previously closed idle sockets
        return OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    @Provides
    @Singleton
    fun provideRetrofit(
        okHttpClient: OkHttpClient,
        moshi: Moshi,
        baseUrl: String
    ): Retrofit {
        val normalized = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        return Retrofit.Builder()
            .baseUrl(normalized)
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

    // P0 FIX: server-side orders — Retrofit impl for OrderApiService.
    @Provides
    @Singleton
    fun provideOrderApiService(retrofit: Retrofit): com.example.data.ai.remote.OrderApiService =
        retrofit.create(com.example.data.ai.remote.OrderApiService::class.java)
}