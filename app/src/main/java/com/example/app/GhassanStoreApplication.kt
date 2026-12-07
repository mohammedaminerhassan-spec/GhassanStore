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
import okio.Path.Companion.toOkioPath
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
                // 20% of the heap is fine on a flagship but too much on a
                // 1-2 GB phone: cap the bitmap cache so image-heavy screens
                // cannot push the process into a low-memory kill.
                val cap = (Runtime.getRuntime().maxMemory() / 5)
                    .coerceAtMost(64L * 1024 * 1024)
                MemoryCache.Builder()
                    .maxSizeBytes(cap)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve("image_cache").toOkioPath())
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
        installCrashHandler()
        secureStorage.warmUpAsync()
        TokenStore.init(this)
        TokenStore.bind(secureStorage)
        CallRepository.bind(callRepository)
        SyncManager(this)
        initCrashReporting()
    }

    /**
     * Last line of defence.
     *
     * Without this, any exception that escapes a composable or a main
     * thread coroutine kills the process and Android shows
     * "Ghassanstore s'arrete systematiquement" with NOTHING recorded
     * anywhere: no logcat file, no Crashlytics report, no way to find out
     * which screen died. The handler writes the stack trace to a file in
     * the app's own storage so the next run can show it, and forwards it to
     * Crashlytics when that is available.
     */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val dir = java.io.File(filesDir, "crashes").apply { mkdirs() }
                val stamp = java.text.SimpleDateFormat(
                    "yyyyMMdd-HHmmss-SSS", java.util.Locale.US
                ).format(java.util.Date())
                java.io.File(dir, "crash-$stamp.txt").writeText(
                    buildString {
                        append("thread: ").append(thread.name).append('\n')
                        append("version: ").append(BuildConfig.VERSION_NAME).append('\n')
                        append("base_url: ").append(BuildConfig.BASE_URL).append('\n')
                        append("--- stack trace ---\n")
                        append(android.util.Log.getStackTraceString(throwable))
                    }
                )
                // Keep only the ten most recent reports.
                dir.listFiles()
                    ?.sortedByDescending { it.lastModified() }
                    ?.drop(10)
                    ?.forEach { runCatching { it.delete() } }
            } catch (_: Throwable) {
            }
            try {
                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                    .recordException(throwable)
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun initCrashReporting() {
        try {
            // Crash reporting is ON by default: an app that "keeps stopping"
            // is unusable and the owner has no way to see why. The setting
            // can still be switched off from the settings screen.
            val enabled = try {
                getSharedPreferences("ghassanstore_ui_prefs", MODE_PRIVATE)
                    .getBoolean("crashlytics_enabled", true)
            } catch (_: Exception) { true }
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
