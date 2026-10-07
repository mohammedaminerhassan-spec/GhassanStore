package com.example.data.media

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

object ReelPlayerBudget {
    private val permits = kotlinx.coroutines.sync.Semaphore(2)
    suspend fun acquire() = permits.acquire()
    fun tryAcquire(): Boolean = permits.tryAcquire()
    fun release() = permits.release()
}

@Singleton
class ExoPlayerManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cache: ExoPlayerCache
) {
    private val players = mutableMapOf<String, ExoPlayer>()
    private val lock = Any()
    private val maxPlayers = 2

    private fun buildPlayer(): ExoPlayer {
        val cacheSourceFactory = CacheDataSource.Factory()
            .setCache(cache.simpleCache)
            .setUpstreamDataSourceFactory(DefaultDataSource.Factory(context))
        val mediaSourceFactory = DefaultMediaSourceFactory(context)
            .setDataSourceFactory(cacheSourceFactory)
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                volume = 1f
            }
    }

    fun getOrCreate(key: String, uri: String, playWhenReady: Boolean = true): ExoPlayer {
        synchronized(lock) {
            val existing = players[key]
            if (existing != null) {
                existing.playWhenReady = playWhenReady
                return existing
            }

            if (players.size >= maxPlayers) {
                val evict = players.keys.firstOrNull { it != key }
                if (evict != null) releaseLocked(evict)
            }
            val player = buildPlayer()
            try {
                player.setMediaItem(MediaItem.fromUri(Uri.parse(uri)))
                player.prepare()
                player.playWhenReady = playWhenReady
            } catch (_: Exception) {

            }
            players[key] = player
            return player
        }
    }

    fun prefetch(key: String, uri: String) {
        synchronized(lock) {
            if (players.containsKey(key) || players.size >= maxPlayers) return
            try {
                val player = buildPlayer()
                player.setMediaItem(MediaItem.fromUri(Uri.parse(uri)))
                player.prepare()
                player.playWhenReady = false
                player.volume = 0f
                players[key] = player
            } catch (_: Exception) {  }
        }
    }

    fun setMuted(key: String, muted: Boolean) {
        synchronized(lock) {
            try { players[key]?.volume = if (muted) 0f else 1f } catch (_: Exception) {}
        }
    }

    fun pause(key: String) {
        synchronized(lock) {
            try { players[key]?.playWhenReady = false } catch (_: Exception) {}
        }
    }

    fun resume(key: String) {
        synchronized(lock) {
            try { players[key]?.playWhenReady = true } catch (_: Exception) {}
        }
    }

    fun release(key: String) {
        synchronized(lock) { releaseLocked(key) }
    }

    private fun releaseLocked(key: String) {
        try { players.remove(key)?.release() } catch (_: Exception) {}
    }

    fun releaseAll() {
        synchronized(lock) {
            val keys = players.keys.toList()
            keys.forEach { releaseLocked(it) }
        }
    }
}
