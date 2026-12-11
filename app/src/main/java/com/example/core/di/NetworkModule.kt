package com.example.core.di
import android.content.Context
import com.example.data.ai.remote.AiApiService
import com.example.data.ai.remote.AiContentModerationService
import com.example.data.ai.remote.AuthApiService
import com.example.data.ai.remote.PayPalApiService
import com.example.core.security.SecureStorage
import com.squareup.moshi.Moshi
import com.example.BuildConfig
import org.json.JSONObject
import dagger.Module
import dagger.Provides
import javax.inject.Qualifier
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.Authenticator
import okhttp3.CertificatePinner
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton
internal object TokenRefreshLock {
    // Shared monitor single-flight for the BLOCKING refresh path, used by
    // both the OkHttp Authenticator and AuthStore.tryRefreshTokenSilently
    // (via NetworkModule.refreshBlocking) so the two can never rotate the
    // same refresh token concurrently (reuse would look like replay).
    val syncLock = Any()
}

internal object RefreshFailFast {
    private const val WINDOW_MS = 30_000L
    private val state = java.util.concurrent.atomic.AtomicReference<Pair<String, Long>?>(null)
    fun isBlocked(candidate: String): Boolean {
        val (tok, at) = state.get() ?: return false
        return candidate == tok && System.currentTimeMillis() - at < WINDOW_MS
    }
    fun mark(failed: String) {
        state.set(failed to System.currentTimeMillis())
    }
    fun reset() {
        state.set(null)
    }
}
internal /**
 * Qualifies the OkHttp client that talks to the object store.
 *
 * It is a separate client because a direct upload is a long running PUT of
 * a whole video to a host that is not the API host: the API client would
 * apply the API timeouts to it, and it would attach the bearer token to a
 * third party host.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class StorageClient

object CertPinning {
    private val configuredPins: List<String> by lazy {
        BuildConfig.CERT_PINS.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }
    fun build(): CertificatePinner? {
        if (configuredPins.isEmpty()) return null
        val host = runCatching { java.net.URI(BuildConfig.BASE_URL).host?.lowercase() }.getOrNull()
        // F-24: pins present but unusable must fail closed in release — a
        // silently disabled pinner is worse than no pinning story at all
        // because it looks configured. Empty pins (dev/tunnel builds) keep
        // the warn-only path enforced by the build-time guard.
        if (host.isNullOrBlank()) {
            if (!BuildConfig.DEBUG) {
                throw IllegalStateException("CERT_PINS set but BASE_URL host is unparseable; refusing to run unpinned")
            }
            return null
        }
        return try {
            CertificatePinner.Builder().apply {
                configuredPins.forEach { add(host, it) }
            }.build()
        } catch (e: Exception) {
            if (!BuildConfig.DEBUG) {
                throw IllegalStateException("Invalid CERT_PINS configuration; refusing to run unpinned", e)
            }
            android.util.Log.e("CertPinning", "invalid CERT_PINS configuration, pinning disabled (debug only)", e)
            null
        }
    }
}

/**
 * The ngrok free tier answers a request with an HTML "browser warning"
 * interstitial unless the request carries `ngrok-skip-browser-warning`.
 * A native app receives that page too, and the JSON parser then chokes on it.
 *
 * The header used to be sent only in debug builds, so a RELEASE build
 * pointed at the ngrok domain (the domain the API is actually served from
 * while the tunnel is up) got the interstitial instead of the payload.
 * It is now sent for every request that goes to a tunnel host, in every
 * build type.
 */
internal object TunnelHeaders {
    private val TUNNEL_SUFFIXES = listOf(
        "ngrok.io",
        "ngrok-free.app",
        "ngrok-free.dev",
        "ngrok.app",
        "trycloudflare.com",
        "loca.lt",
        "serveo.net"
    )
    fun isTunnelHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase() ?: return false
        if (h.isEmpty()) return false
        return TUNNEL_SUFFIXES.any { h == it || h.endsWith(".$it") }
    }
    fun apply(builder: okhttp3.Request.Builder, host: String?) {
        if (isTunnelHost(host)) {
            builder.header("ngrok-skip-browser-warning", "true")
        }
    }
}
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
        // All DTOs carry @JsonClass(generateAdapter = true) so Moshi uses the
        // generated adapter directly. KotlinJsonAdapterFactory (reflection) is
        // intentionally omitted: it would prevent R8 from stripping reflection
        // call sites, inflate the APK, and slow down the first parse.
        .build()
    @Provides
    @Singleton
    @Named("refresh_client")
    fun provideRefreshClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        // 15s read timeout aborted refreshes while Neon woke from suspend
        // (observed 7-15s upstream); 30s matches the server-side budget.
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .apply { CertPinning.build()?.let { certificatePinner(it) } }
        .build()
    @Provides
    @Singleton
    fun provideAuthenticator(
        secureStorage: SecureStorage,
        @Named("refresh_client") refreshClient: OkHttpClient
    ): Authenticator {
        // Plain monitor single-flight (H2): the Authenticator callback is
        // synchronous on an OkHttp thread. The previous runBlocking +
        // coroutine Mutex held a Mutex across the whole refresh network call
        // while every other 401 blocked its OkHttp thread inside runBlocking,
        // starving the dispatcher (24/host). The single-flight now lives in
        // refreshBlocking (shared with AuthStore.tryRefreshTokenSilently so
        // both paths serialize on the same monitor).
        return Authenticator { _: Route?, response: Response ->
            if (responseCount(response) >= 2) return@Authenticator null
            val original = response.request
            val path = original.url.encodedPath
            if (isPublicPath(path)) return@Authenticator null
            val sentToken = original.header("Authorization")?.removePrefix("Bearer ")?.trim()
            if (sentToken.isNullOrBlank()) return@Authenticator null
            val tokenToUse = refreshBlocking(refreshClient, secureStorage, sentToken)
            tokenToUse?.let {
                original.newBuilder()
                    .header("Authorization", "Bearer $it")
                    .build()
            }
        }
    }
    /**
     * Single-flight blocking refresh shared by the OkHttp Authenticator and
     * AuthStore.tryRefreshTokenSilently. Serialized on
     * TokenRefreshLock.syncLock so the two paths can never spend the same
     * refresh token concurrently (server-side reuse detection would revoke
     * the whole token family). [sentToken] is the access token the caller
     * just failed with; if storage already holds a different one (another
     * caller rotated first), it is returned as-is.
     */
    fun refreshBlocking(refreshClient: OkHttpClient, secureStorage: SecureStorage, sentToken: String?): String? =
        synchronized(TokenRefreshLock.syncLock) {
            val attempt: () -> String? = attempt@{
                val current = com.example.core.security.TokenStore.getToken()
                    ?: secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
                if (!current.isNullOrBlank() && current != sentToken) {
                    return@attempt current
                }
                val refreshToken = secureStorage.getString(SecureStorage.KEY_REFRESH_TOKEN)
                if (refreshToken.isNullOrBlank()) return@attempt null
                if (RefreshFailFast.isBlocked(refreshToken)) return@attempt null
                val (newToken, nextRefresh) = performRefresh(refreshClient, refreshToken)
                    ?: return@attempt null
                // F-17: memory FIRST, unconditionally. The server has already
                // rotated the refresh token; discarding newToken because a
                // disk put failed would strand the stored credential dead.
                com.example.core.security.TokenStore.cacheToken(newToken)
                val latest = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
                if (!latest.isNullOrBlank() && latest != sentToken && latest != newToken) {
                    // Another writer (login) stored a newer access token.
                    // Still persist the rotated refresh token so the stored
                    // credential survives the server-side rotation.
                    if (!nextRefresh.isNullOrBlank()) {
                        com.example.core.security.TokenStore.persistRefreshToken(nextRefresh)
                    }
                    return@attempt latest
                }
                // F-18: single-writer persistence via TokenStore (serialized
                // on this same syncLock). Even if both puts fail, newToken
                // stays in the memory cache and is returned for this request;
                // persistence is retried on the next rotation/login write.
                com.example.core.security.TokenStore.setTokenPair(newToken, nextRefresh)
                RefreshFailFast.reset()
                newToken
            }
            attempt()
        }

    private fun performRefresh(
        client: OkHttpClient,
        refreshToken: String
    ): Pair<String, String?>? {
        val payload = try {
            JSONObject().apply { put("refresh_token", refreshToken) }.toString()
        } catch (_: Exception) {
            return null
        }
        val request = Request.Builder()
            .url(BuildConfig.BASE_URL.trimEnd('/') + "/api/v1/auth/refresh")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .header("Accept", "application/json")
            .header("X-App-Version", BuildConfig.VERSION_NAME)
            .header("X-Platform", "android")
            .apply { TunnelHeaders.apply(this, java.net.URI(BuildConfig.BASE_URL).host) }
            .build()
        return try {
            client.newCall(request).execute().use { refreshResp ->
                if (!refreshResp.isSuccessful) {
                    // F-33: fail-fast only for a definitively rejected refresh
                    // token (401/403). 5xx/transient failures must not block
                    // retries for 30s — the next 401 may succeed.
                    if (refreshResp.code() == 401 || refreshResp.code() == 403) {
                        RefreshFailFast.mark(refreshToken)
                    }
                    return null
                }
                val raw = refreshResp.body?.string()
                if (raw.isNullOrBlank()) {
                    return null
                }
                val json = try { JSONObject(raw) } catch (_: Exception) { null }
                if (json == null) {
                    return@use null
                }
                val access = json.optString("token", "").ifBlank {
                    json.optString("access_token", "")
                }
                if (access.isBlank()) {
                    return null
                }
                val nextRefresh = json.optString("refresh_token", "")
                access to nextRefresh.ifBlank { null }
            }
        } catch (_: Exception) {
            // F-33: network failures do not mark fail-fast; the authenticator's
            // response-count limit (provideAuthenticator) bounds retry loops.
            null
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
        // F-35: case-sensitive — paths are case-sensitive server-side, and
        // lowercasing could misclassify a lookalike path as public.
        val normalized = path.trim().trimEnd('/')
        if (normalized in PUBLIC_PATHS) return true
        if (normalized.startsWith("/api/v1/health/")) return true
        return false
    }

    /**
     * The product and reel FEEDS are viewer independent as long as the caller
     * does not ask for a specific merchant.
     *
     * The backend answers a feed request without a merchant scope with exactly
     * the same payload for every caller, and it marks that response
     * `Cache-Control: public`. The reverse proxy (and any CDN in front of it)
     * can only reuse such a response when the request itself carries no
     * `Authorization` header - nginx's `proxy_cache_bypass $http_authorization`
     * skips the cache for every authenticated request. The Android client used
     * to attach the bearer token to *every* call, so the shared feed cache was
     * effectively dead and every feed request reached the backend.
     *
     * When a merchant scope IS requested the header is kept, because that
     * variant can contain products that are still pending moderation and must
     * only be visible to their owner.
     */
    private fun isViewerIndependentFeed(method: String, url: okhttp3.HttpUrl): Boolean {
        // ONLY a read of the unscoped feed is viewer independent.
        //
        // POST /api/v1/products and POST /api/v1/reels share the same PATH,
        // but they are writes: they need the bearer token, otherwise the
        // backend answers 401 and the publish silently fails ("server
        // rejected reel upload", product kept only on the phone).
        // The OkHttp Authenticator could not recover either, because it only
        // retries when a token was actually sent.
        if (!method.equals("GET", ignoreCase = true)) return false
        val path = url.encodedPath.trimEnd('/')
        if (path != "/api/v1/products" && path != "/api/v1/reels") return false
        // Backend-verified scoping params (ProductController.cc:152-153,
        // ReelController.cc:128-130): merchant_id/merchantId (+ user_id on
        // reels). owner_id/scope are not accepted by the backend today but
        // are kept as scoping signals so a future backend param can never
        // silently downgrade an owner-scoped request to the public variant.
        if (url.queryParameter("merchant_id") != null) return false
        if (url.queryParameter("merchantId") != null) return false
        if (url.queryParameter("user_id") != null) return false
        if (url.queryParameter("owner_id") != null) return false
        if (url.queryParameter("scope") != null) return false
        return true
    }
    @Provides
    @Singleton
    fun provideOkHttpClient(
        @ApplicationContext context: Context,
        secureStorage: SecureStorage,
        authenticator: Authenticator
    ): OkHttpClient {
        val httpCache = okhttp3.Cache(
            java.io.File(context.cacheDir, "http_cache"),
            20L * 1024L * 1024L
        )
        return OkHttpClient.Builder()
            .cache(httpCache)
            .protocols(listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .dispatcher(Dispatcher().apply {
                maxRequests = 96
                maxRequestsPerHost = 24
            })
            .connectionPool(ConnectionPool(20, 5, TimeUnit.MINUTES))
            // HTTP logging in debug builds only (HEADERS, Authorization
            // redacted). BuildConfig.DEBUG is a compile-time constant, so
            // release builds dead-strip this branch.
            .apply {
                if (BuildConfig.DEBUG) {
                    addInterceptor(HttpLoggingInterceptor().apply {
                        level = HttpLoggingInterceptor.Level.HEADERS
                        redactHeader("Authorization")
                    })
                }
            }
            .addInterceptor { chain ->
                val original = chain.request()
                val host = original.url.host.lowercase()
                val firstParty = isFirstPartyHost(host)
                val path = original.url.encodedPath
                val method = original.method.uppercase()
                val isPublic = isPublicPath(path)
                val token = if (firstParty && !isPublic && !isViewerIndependentFeed(method, original.url)) {
                    // Memory cache first (H6): survives a flaky Keystore put
                    // during rotation instead of re-sending the stale token.
                    com.example.core.security.TokenStore.getToken()
                        ?: secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
                } else null
                val builder = original.newBuilder()
                    .header("X-App-Version", BuildConfig.VERSION_NAME)
                    .header("X-Platform", "android")
                    .header("Accept", "application/json")
                    .apply { TunnelHeaders.apply(this, original.url.host) }
                    .header("X-Correlation-ID", java.util.UUID.randomUUID().toString())
                if (!token.isNullOrBlank()) {
                    builder.header("Authorization", "Bearer $token")
                }
                // F-34: exact segment match — contains("/reels") also matched
                // POST like/comment sub-paths, giving them 180s timeouts.
                val isUpload = firstParty && method == "POST" &&
                    (path == "/api/v1/products" || path == "/api/v1/reels" ||
                        path.endsWith("/media/upload"))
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
            .apply { CertPinning.build()?.let { certificatePinner(it) } }
            .build()
    }
    /**
     * The client used for the direct upload to the object store.
     *
     * No auth interceptor: the presigned URL carries its own signature and
     * the bearer token must never leave the API host. The timeouts are
     * generous because a reel can be tens of megabytes on a slow
     * connection.
     */
    @Provides
    @Singleton
    @StorageClient
    fun provideStorageOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(300, TimeUnit.SECONDS)
            .writeTimeout(300, TimeUnit.SECONDS)
            // F-27: bounded overall call time — a hung upload must not hold
            // a dispatcher slot (maxRequestsPerHost=6) forever.
            .callTimeout(10, TimeUnit.MINUTES)
            .retryOnConnectionFailure(true)
            .dispatcher(Dispatcher().apply {
                maxRequests = 12
                maxRequestsPerHost = 6
            })
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .build()
    }
    // F-26: exact configured-host match only in release. The previous
    // "*.ghassanstore.ma" wildcard sent the bearer to every subdomain.
    // Parsed once (lazy) instead of per-request.
    private val configuredBaseHost: String? by lazy {
        runCatching { java.net.URI(BuildConfig.BASE_URL).host?.lowercase() }.getOrNull()
    }
    private fun isFirstPartyHost(host: String): Boolean {
        if (configuredBaseHost != null && host == configuredBaseHost) return true
        if (BuildConfig.DEBUG) {
            if (host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2") return true
            // Match real private IPv4 literals only: the old prefix checks
            // accepted host names like 192.168.evil.com and leaked the bearer.
            val octets = host.split('.')
            if (octets.size == 4) {
                val nums = octets.map { it.toIntOrNull() }
                if (nums.all { it != null && it in 0..255 }) {
                    val a = nums[0]!!
                    val b = nums[1]!!
                    if (a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)) return true
                }
            }
            if (host.endsWith(".ngrok.io") || host.endsWith(".ngrok-free.app") ||
                host.endsWith(".ngrok-free.dev") ||
                host.endsWith(".loca.lt") || host.endsWith(".serveo.net")) return true
        }
        return false
    }
    @Provides
    @Singleton
    @Named("ws_client")
    fun provideWsOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            // WebSocket upgrade requires HTTP/1.1: with HTTP/2 preferred the
            // handshake went out as extended CONNECT, which the ngrok edge
            // never upgraded (chat stayed in "reconnecting" forever and no
            // attempt ever reached nginx). Verified live: HTTP/1.1 -> 101.
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .apply { CertPinning.build()?.let { certificatePinner(it) } }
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
