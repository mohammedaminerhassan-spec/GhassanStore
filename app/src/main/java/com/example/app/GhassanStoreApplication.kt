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

    // P4 FIX: حقن singleton الجلسة (يُحقن في onCreate قبل أي تحميل صور).
    // بدونه كانت صور /media/private تفشل 401 بصمت (Coil بلا Authorization).
    @Inject
    lateinit var secureStorage: com.example.core.security.SecureStorage

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val baseUrl = BuildConfig.BASE_URL.trimEnd('/')
        // Same relative→absolute resolution as before, now as a Coil 3 fetcher.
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
                // P4 FIX: الوسائط الخاصة تتطلب JWT (كانت 401 صامتة في الشات).
                // العامة بلا هيدر (كاش CDN مشترك غير ملوث بهوية).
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
            // أقوى تنظيم RAM: حد 12% للذاكرة (~30-50MB بدل 150MB) + 80MB للقرص + بدون hardware bitmaps الضخمة
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.12)
                    .strongReferencesEnabled(true)
                    .build()
            }
            .diskCache {
                // Default directory inside cacheDir (wiped by Settings → clear cache).
                // 80MB cap preserved; no okio Path wrangling needed.
                DiskCache.Builder()
                    .maxSizeBytes(80L * 1024 * 1024)
                    .build()
            }
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            // Aggressive caching (replaces Coil 2 `respectCacheHeaders(false)`,
            // which has no Coil 3 equivalent): CDN/backend media often ships
            // without cache headers — still keep it on disk.
            .networkCachePolicy(CachePolicy.ENABLED)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        TokenStore.init(this)
        SyncManager(this)
        initCrashReporting()
    }

    /**
     * Crashlytics is OPT-IN and OFF by default: no Firebase console setup, no
     * google-services backend change → zero reports leave the device.
     * Enable for your own builds via secure prefs key "crashlytics_enabled"
     * (Settings → Support), or force in CI with `-PcrashlyticsEnabled=true`.
     * Release builds keep mapping upload via the crashlytics gradle plugin.
     */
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
            // Firebase not configured (CI dummy google-services.json) — must never crash the app.
        }
    }
}