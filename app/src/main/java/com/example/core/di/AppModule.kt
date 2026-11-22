package com.example.core.di
import android.util.Log
import com.example.core.common.ApplicationScope
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton
@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope {
        // Without a handler, one failed child (DB, sync, WebSocket) escapes
        // to the default uncaught-exception handler and kills the whole app —
        // exactly what users saw when the phone went offline at startup.
        // SupervisorJob keeps siblings alive; the handler only logs the failure.
        val handler = CoroutineExceptionHandler { _, throwable ->
            Log.e("AppScope", "Unhandled exception in application scope", throwable)
        }
        return CoroutineScope(SupervisorJob() + handler)
    }
}
