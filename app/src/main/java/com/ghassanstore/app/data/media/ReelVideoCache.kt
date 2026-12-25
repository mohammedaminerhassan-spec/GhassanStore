package com.ghassanstore.app.data.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.ghassanstore.app.core.di.CertPinning
import com.ghassanstore.app.core.di.TunnelHeaders
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.io.File
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
object ReelVideoCache {
    private const val CACHE_DIR_NAME = "reel_video_cache"
    private const val MAX_CACHE_BYTES = 120L * 1024L * 1024L

    @Volatile
    private var simpleCache: SimpleCache? = null
    @Volatile
    private var dbProvider: StandaloneDatabaseProvider? = null
    private val cacheLock = Any()

    private val mediaHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor { chain ->
                val req = chain.request()
                val builder = req.newBuilder()
                TunnelHeaders.apply(builder, req.url.host)
                chain.proceed(builder.build())
            }
            .apply { CertPinning.build()?.let { certificatePinner(it) } }
            .build()
    }

    fun getCache(context: Context): SimpleCache {
        simpleCache?.let { return it }
        synchronized(cacheLock) {
            simpleCache?.let { return it }
            val appCtx = context.applicationContext
            val dir = File(appCtx.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }
            val provider = dbProvider ?: StandaloneDatabaseProvider(appCtx).also { dbProvider = it }
            val evictor = LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES)
            return SimpleCache(dir, evictor, provider).also { simpleCache = it }
        }
    }

    fun cacheDataSourceFactory(context: Context): DataSource.Factory {
        val upstream = OkHttpDataSource.Factory(mediaHttpClient)
            .setUserAgent("GhassanStore-Android/1.0")
        return CacheDataSource.Factory()
            .setCache(getCache(context))
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun createReelPlayer(context: Context): ExoPlayer {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                 1_500,
                 15_000,
                 500,
                 1_000
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val mediaSourceFactory = DefaultMediaSourceFactory(cacheDataSourceFactory(context))

        return ExoPlayer.Builder(context.applicationContext)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                repeatMode = ExoPlayer.REPEAT_MODE_ONE
            }
    }
}
