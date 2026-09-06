package com.example.core.di

import com.example.core.common.ApplicationScope
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    /**
     * Senior fix: previously empty module — now provides Application-scoped CoroutineScope
     * for singletons (SyncManager, CallSignaling, etc.) instead of leaking GlobalScope / CoroutineScope(Dispatchers.IO).
     */
    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope = CoroutineScope(SupervisorJob())
}