package com.example.data.media

import android.content.Context
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * P1 player migration prep: 200MB disk cache shared by all reel ExoPlayers.
 * Reduces re-buffering when swiping back/forth in the vertical pager (±1 prefetch
 * warms the cache; see ExoPlayerManager).
 */
@Singleton
class ExoPlayerCache @Inject constructor(
    @ApplicationContext private val context: Context
) {
    val simpleCache: SimpleCache by lazy {
        val cacheDir = File(context.cacheDir, "reel_video_cache")
        val evictor = LeastRecentlyUsedCacheEvictor(200L * 1024L * 1024L) // 200MB
        SimpleCache(cacheDir, evictor, StandaloneDatabaseProvider(context))
    }

    fun release() {
        try { simpleCache.release() } catch (_: Exception) {}
    }

    companion object {
        @Volatile private var shared: SimpleCache? = null
        /** Composition-friendly shared 200MB cache without Hilt lookup. */
        fun shared(context: Context): SimpleCache {
            return shared ?: synchronized(this) {
                shared ?: run {
                    val app = context.applicationContext
                    val dir = File(app.cacheDir, "reel_video_cache")
                    val created = SimpleCache(
                        dir,
                        LeastRecentlyUsedCacheEvictor(200L * 1024L * 1024L),
                        StandaloneDatabaseProvider(app)
                    )
                    shared = created
                    created
                }
            }
        }
    }
}
