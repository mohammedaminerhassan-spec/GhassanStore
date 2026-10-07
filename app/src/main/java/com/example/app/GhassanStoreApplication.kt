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
import com.example.data.ai.remote.TokenStore
import com.example.data.sync.SyncManager
import dagger.hilt.android.HiltAndroidApp
import okhttp3.OkHttpClient
import javax.inject.Inject

@HiltAndroidApp
class GhassanStoreApplication : Application(), SingletonImageLoader.Factory, Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var secureStorage: com.example.core.security.SecureStorage

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val baseUrl = BuildConfig.BASE_URL.trimEnd('/')

        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val original = chain.request()
                val url = original.url.toString()
                val reqBuilder = if (url.startsWith("http://") || url.startsWith("https://")) {
                    original.newBuilder()
                } else {
                    val resolved = "$baseUrl$url"
                    original.newBuilder().url(resolved)
                }

                try {
                    if (::secureStorage.isInitialized &&
                        original.url.encodedPath.contains("/media/private/")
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
                    .strongReferencesEnabled(false)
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
