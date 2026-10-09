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

    @Volatile private var lastFailedRefreshToken: String? = null
    @Volatile private var lastFailedAtMs: Long = 0L
    private const val REFRESH_FAIL_FAST_MS = 30_000L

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

    @Provides
    @Singleton
    fun provideRefreshMutex(): Mutex = Mutex()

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

        if (responseCount(response) >= 2) return@Authenticator null
        val original = response.request
        val path = original.url.encodedPath
        if (isPublicPath(path)) return@Authenticator null

        val sentToken = original.header("Authorization")?.removePrefix("Bearer ")?.trim()
        if (sentToken.isNullOrBlank()) return@Authenticator null

        return@Authenticator runBlocking {
            val snapshot: String? = refreshMutex.withLock {
                val current = try {
                    secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
                } catch (_: Exception) { null }
                if (!current.isNullOrBlank() && current != sentToken) {
                    return@withLock "__RETRY__:$current"
                }
                try {
                    secureStorage.getString(SecureStorage.KEY_REFRESH_TOKEN)
                } catch (_: Exception) { null }
            }
            if (snapshot != null && snapshot.startsWith("__RETRY__:")) {
                val current = snapshot.removePrefix("__RETRY__:")
                return@runBlocking original.newBuilder()
                    .header("Authorization", "Bearer $current")
                    .build()
            }
            val refreshToken = snapshot
            if (refreshToken.isNullOrBlank()) return@runBlocking null
            if (refreshToken == lastFailedRefreshToken &&
                System.currentTimeMillis() - lastFailedAtMs < REFRESH_FAIL_FAST_MS
            ) return@runBlocking null

            val (newToken: String?, newRefresh: String?, ok: Boolean) = try {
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
                    if (!refreshResp.isSuccessful) {
                        lastFailedRefreshToken = refreshToken
                        lastFailedAtMs = System.currentTimeMillis()
                        return@runBlocking null
                    }
                    val body = refreshResp.body?.string() ?: run {
                        lastFailedRefreshToken = refreshToken
                        lastFailedAtMs = System.currentTimeMillis()
                        return@runBlocking null
                    }
                    val nt = try {
                        JSONObject(body).optString("token", "").ifBlank {
                            JSONObject(body).optString("access_token", "")
                        }
                    } catch (_: Exception) { "" }
                    if (nt.isBlank()) {
                        lastFailedRefreshToken = refreshToken
                        lastFailedAtMs = System.currentTimeMillis()
                        return@runBlocking null
                    }
                    val nr = try { JSONObject(body).optString("refresh_token", "") } catch (_: Exception) { "" }
                    Triple(nt, nr.ifBlank { null }, true)
                }
            } catch (_: Exception) {
                Triple(null, null, false)
            }
            if (!ok || newToken.isNullOrBlank()) return@runBlocking null
            refreshMutex.withLock {
                val currentNow = try {
                    secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
                } catch (_: Exception) { null }
                if (!currentNow.isNullOrBlank() && currentNow != sentToken && currentNow != newToken) {
                    return@withLock currentNow
                }
                try {
                    secureStorage.putString(SecureStorage.KEY_AUTH_TOKEN, newToken)
                    if (!newRefresh.isNullOrBlank()) {
                        secureStorage.putString(SecureStorage.KEY_REFRESH_TOKEN, newRefresh)
                    }
                } catch (_: Exception) {
                    return@runBlocking null
                }
                lastFailedRefreshToken = null
                newToken
            }?.let { tokenToUse ->
                original.newBuilder()
                    .header("Authorization", "Bearer $tokenToUse")
                    .build()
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

    private val PUBLIC_PATHS: Set<String> = setOf(
        "/api/v1/auth/login",
        "/api/v1/auth/register",
        "/api/v1/auth/google-login",
        "/api/v1/auth/facebook-login",
        "/api/v1/auth/firebase-login",
        "/api/v1/auth/refresh",
        "/api/v1/auth/check-email",
        "/api/v1/auth/verify-email",
        "/api/v1/auth/request-password-reset",
        "/api/v1/auth/verify-reset-code",
        "/api/v1/auth/reset-password",
        "/api/v1/health",
        "/api/v1/health/live",
        "/api/v1/health/ready"
    )

    private fun isPublicPath(path: String): Boolean {
        val normalized = path.trim().lowercase().trimEnd('/')
        if (normalized in PUBLIC_PATHS) return true
        if (normalized.startsWith("/api/v1/health/")) return true
        return false
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(
        secureStorage: SecureStorage,
        authenticator: Authenticator
    ): OkHttpClient {

        val loggingInterceptor = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.HEADERS else HttpLoggingInterceptor.Level.NONE
            redactHeader("Authorization")
        }
        return OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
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

                    .header("X-Correlation-ID", java.util.UUID.randomUUID().toString())
                if (!token.isNullOrBlank()) {
                    builder.header("Authorization", "Bearer $token")
                }
                val isUpload = path.contains("/media/upload") || path.contains("/reels")
                val activeChain = if (isUpload) {
                    chain.withConnectTimeout(60, TimeUnit.SECONDS)
                        .withReadTimeout(180, TimeUnit.SECONDS)
                        .withWriteTimeout(180, TimeUnit.SECONDS)
                } else {
                    chain
                }
                activeChain.proceed(builder.build())
            }
            .authenticator(authenticator)
            .build()
    }

    @Provides
    @Singleton
    @Named("ws_client")
    fun provideWsOkHttpClient(): OkHttpClient {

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

    @Provides
    @Singleton
    fun provideOrderApiService(retrofit: Retrofit): com.example.data.ai.remote.OrderApiService =
        retrofit.create(com.example.data.ai.remote.OrderApiService::class.java)
}
