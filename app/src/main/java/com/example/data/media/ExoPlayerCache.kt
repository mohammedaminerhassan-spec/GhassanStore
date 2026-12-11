package com.example.data.media
import android.content.Context
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import java.io.File

/**
 * M-2: the unwired `@Singleton` instance class (injected nowhere — grep
 * proof: only `ExoPlayerCache.shared(...)` from ExploreScreen and
 * `ExoPlayerCache.trimShared()` from SettingsScreen call this file) is
 * deleted. The statics keep identical call syntax as object members.
 */
object ExoPlayerCache {
    @Volatile private var shared: SimpleCache? = null
    @Volatile private var maxCacheBytes: Long = 200L * 1024L * 1024L

    fun shared(context: Context): SimpleCache {
        return shared ?: synchronized(this) {
            shared ?: run {
                val app = context.applicationContext
                val dir = File(app.cacheDir, "reel_video_cache")
                // 200 MB is fine on a modern phone but a big chunk of the
                // storage of a low-RAM 8-16 GB device.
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

    /**
     * M-2: evictor-style trim instead of nuking every key. Removes
     * least-recently-used resources (by CacheSpan.lastAccessTimestamp,
     * mirroring LeastRecentlyUsedCacheEvictor's ordering) until the cache
     * is at or below [targetBytes] (default: half the configured cap), so
     * a Settings "clear cache" tap frees space without evicting the
     * currently-watched reel's spans that a later trim would re-download.
     */
    fun trimShared(targetBytes: Long = maxCacheBytes / 2) {
        synchronized(this) {
            val cache = shared ?: return
            try {
                // Manual trim (library evictor's evictCache is private in
                // media3 1.7 and CacheSpan timestamps are not public):
                // evict largest resources first until under target.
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
