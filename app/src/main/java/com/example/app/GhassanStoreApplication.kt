package com.example.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.request.CachePolicy
import com.example.BuildConfig
import com.example.data.ai.remote.AiApiClient
import com.example.data.ai.remote.TokenStore
import com.example.data.sync.SyncManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient

@HiltAndroidApp
class GhassanStoreApplication : Application(), ImageLoaderFactory {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface AppEntryPoint {
        fun aiApiClient(): AiApiClient
    }

    override fun newImageLoader(): ImageLoader {
        val baseUrl = BuildConfig.BASE_URL.trimEnd('/')
        return ImageLoader.Builder(this)
            .okHttpClient(
                OkHttpClient.Builder()
                    .addInterceptor { chain ->
                        val original = chain.request()
                        val url = original.url.toString()
                        if (url.startsWith("http://") || url.startsWith("https://")) {
                            chain.proceed(original)
                        } else {
                            val resolved = "$baseUrl$url"
                            chain.proceed(original.newBuilder().url(resolved).build())
                        }
                    }
                    .build()
            )
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        EntryPointAccessors.fromApplication(this, AppEntryPoint::class.java).aiApiClient()
        TokenStore.init(this)
        SyncManager(this)
    }
}