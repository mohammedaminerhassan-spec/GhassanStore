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
    // P2 FIX: نسخة واحدة process-wide — الكسولة القديمة كانت تبني SimpleCache
    // ثانية على نفس المجلد بجانب companion shared() (فهرسان في الذاكرة على نفس
    // الملفات = خطر تلف/طرد متبادل). الكل يتقاسم المذكورة companion.
    // Delegates to the companion so releaseShared() invalidates all holders.
    val simpleCache: SimpleCache get() = shared(context)

    fun release() {
        try { releaseShared() } catch (_: Exception) {}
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

        /** Releases the process-wide instance so a later shared() rebuilds it. */
        fun releaseShared() {
            synchronized(this) {
                try { shared?.release() } catch (_: Exception) {}
                shared = null
            }
        }
    }
}
