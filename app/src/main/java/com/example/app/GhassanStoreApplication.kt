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
                    // Only ever attach the bearer token to our own API host.
                    // Matching on the path alone would hand the token to any
                    // third-party host whose URL happens to contain
                    // "/media/private/". Relative URLs were rewritten to
                    // baseUrl above, so they already satisfy the host check.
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
                    .maxSizePercent(context, 0.08)
                    .build()
            }
            .diskCache {

                DiskCache.Builder()
                    .maxSizeBytes(80L * 1024 * 1024)
                    .build()
            }
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)

            .networkCachePolicy(CachePolicy.ENABLED)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        TokenStore.init(this)
        // Bind the process-wide singletons that used to rely on someone else
        // having constructed them first. TokenStore accessors are no-ops while
        // unbound, and CallRepository.instance is null until Hilt builds it —
        // both of which failed silently (e.g. FCM token never registered when
        // MyFirebaseMessagingService ran before any ViewModel was created).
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
