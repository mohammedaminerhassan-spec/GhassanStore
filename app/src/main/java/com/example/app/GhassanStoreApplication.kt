package com.example.app

import android.app.Application
import com.example.data.ai.remote.AiApiClient
import com.example.data.ai.remote.TokenStore
import com.example.data.sync.SyncManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@HiltAndroidApp
class GhassanStoreApplication : Application() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface AppEntryPoint {
        fun aiApiClient(): AiApiClient
    }

    override fun onCreate() {
        super.onCreate()
        // Force eager initialization of the static API client (see NetworkModule.provideAiApiClient).
        EntryPointAccessors.fromApplication(this, AppEntryPoint::class.java).aiApiClient()
        TokenStore.init(this)
        SyncManager(this)
    }
}