package com.example.data.media
import android.content.Context
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
@Singleton
class ExoPlayerCache @Inject constructor(
    @ApplicationContext private val context: Context
) {
    val simpleCache: SimpleCache get() = shared(context)
    fun release() {
        try { releaseShared() } catch (_: Exception) {}
    }
    fun trim() {
        trimShared()
    }
    companion object {
        @Volatile private var shared: SimpleCache? = null
        fun shared(context: Context): SimpleCache {
            return shared ?: synchronized(this) {
                shared ?: run {
                    val app = context.applicationContext
                    val dir = File(app.cacheDir, "reel_video_cache")
                    // 200 MB is fine on a modern phone but a big chunk of the
                    // storage of a low-RAM 8-16 GB device.
                    val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                    val cacheBytes = if (am?.isLowRamDevice == true) 50L * 1024L * 1024L else 200L * 1024L * 1024L
                    val created = SimpleCache(
                        dir,
                        LeastRecentlyUsedCacheEvictor(cacheBytes),
                        StandaloneDatabaseProvider(app)
                    )
                    shared = created
                    created
                }
            }
        }
        fun trimShared() {
            synchronized(this) {
                val cache = shared ?: return
                try { cache.keys.toList().forEach { cache.removeResource(it) } } catch (_: Exception) {}
            }
        }
        fun releaseShared() {
            synchronized(this) {
                try { shared?.release() } catch (_: Exception) {}
                shared = null
            }
        }
    }
}
