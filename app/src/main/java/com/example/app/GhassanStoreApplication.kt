package com.example.app
import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import com.example.BuildConfig
import com.example.core.di.CertPinning
import com.example.data.ai.remote.TokenStore
import com.example.data.calls.CallRepository
import com.example.data.sync.SyncManager
import dagger.hilt.android.HiltAndroidApp
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import javax.inject.Inject
@HiltAndroidApp
class GhassanStoreApplication : Application(), SingletonImageLoader.Factory, Configuration.Provider {
    @Inject
    lateinit var workerFactory: HiltWorkerFactory
    @Inject
    lateinit var secureStorage: com.example.core.security.SecureStorage
    @Inject
    lateinit var callRepository: com.example.data.calls.CallRepository
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val baseUrl = BuildConfig.BASE_URL.trimEnd('/')
        val apiHost = baseUrl.toHttpUrlOrNull()?.host.orEmpty()
        val okHttp = OkHttpClient.Builder()
            .apply { CertPinning.build()?.let { certificatePinner(it) } }
            .addInterceptor { chain ->
                val original = chain.request()
                val url = original.url.toString()
                val isAbsolute = url.startsWith("http://") || url.startsWith("https://")
                val resolved = if (isAbsolute) {
                    original
                } else {
                    original.newBuilder().url("$baseUrl$url").build()
                }
                val targetUrl = resolved.url
                val reqBuilder = resolved.newBuilder()
                try {
                    val isFirstPartyHost = apiHost.isNotEmpty() &&
                        targetUrl.host.equals(apiHost, ignoreCase = true)
                    if (isFirstPartyHost &&
                        ::secureStorage.isInitialized &&
                        targetUrl.encodedPath.contains("/media/private/")
                    ) {
                        val token = secureStorage.getStringSafe(
                            com.example.core.security.SecureStorage.KEY_AUTH_TOKEN
                        )
                        if (!token.isNullOrBlank()) {
                            reqBuilder.header("Authorization", "Bearer $token")
                        }
                    }
                } catch (_: Exception) {}
                if (BuildConfig.DEBUG) {
                    reqBuilder.header("ngrok-skip-browser-warning", "true")
                } else {
                    // A release build can be pointed at the tunnel domain as
                    // well. Without this header ngrok answers the image
                    // request with its HTML interstitial and Coil fails to
                    // decode it.
                    com.example.core.di.TunnelHeaders.apply(reqBuilder, targetUrl.host)
                }
                chain.proceed(reqBuilder.build())
            }
            .build()
        return ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttp }))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .maxSizeBytes(150L * 1024 * 1024)
                    .build()
            }
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(CachePolicy.ENABLED)
            .build()
    }
    override fun onCreate() {
        super.onCreate()
        secureStorage.warmUpAsync()
        TokenStore.init(this)
        TokenStore.bind(secureStorage)
        CallRepository.bind(callRepository)
        SyncManager(this)
        initCrashReporting()
    }
    private fun initCrashReporting() {
        try {
            val enabled = try {
                getSharedPreferences("ghassanstore_ui_prefs", MODE_PRIVATE)
                    .getBoolean("crashlytics_enabled", false)
            } catch (_: Exception) { false }
            com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                .setCrashlyticsCollectionEnabled(enabled)
            if (enabled) {
                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                    .setCustomKey("base_url_host", BuildConfig.BASE_URL)
            }
        } catch (_: Exception) {
        }
    }
}
