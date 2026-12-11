package com.example.data.media
import android.content.Context
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import java.io.File
object ExoPlayerCache {
    @Volatile private var shared: SimpleCache? = null
    @Volatile private var maxCacheBytes: Long = 200L * 1024L * 1024L

    fun shared(context: Context): SimpleCache {
        return shared ?: synchronized(this) {
            shared ?: run {
                val app = context.applicationContext
                val dir = File(app.cacheDir, "reel_video_cache")
                val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                val cacheBytes = if (am?.isLowRamDevice == true) 50L * 1024L * 1024L else 200L * 1024L * 1024L
                maxCacheBytes = cacheBytes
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
    fun trimShared(targetBytes: Long = maxCacheBytes / 2) {
        synchronized(this) {
            val cache = shared ?: return
            try {
                val perKey = cache.keys.mapNotNull { key ->
                    val spans = cache.getCachedSpans(key)
                    if (spans.isEmpty()) null else key to spans.sumOf { it.length }
                }
                var total = perKey.sumOf { it.second }
                if (total <= targetBytes) return
                for ((key, size) in perKey.sortedByDescending { it.second }) {
                    if (total <= targetBytes) break
                    cache.removeResource(key)
                    total -= size
                }
            } catch (_: Exception) {}
        }
    }

    fun releaseShared() {
        synchronized(this) {
            try { shared?.release() } catch (_: Exception) {}
            shared = null
        }
    }
}
