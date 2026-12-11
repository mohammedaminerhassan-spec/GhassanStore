package com.example.core.di
import android.util.Log
import com.example.core.common.ApplicationScope
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
        // SupervisorJob keeps siblings alive. F-36: failures are also
        // forwarded to Crashlytics (recordException is a no-op when the
        // user-facing collection toggle is off — GhassanStoreApplication
        // applies that pref at startup — so opt-out is respected without
        // blocking this handler thread on a prefs read). Defaulting the
        // scope to IO prevents accidental CPU-pool blocking work.
        val handler = CoroutineExceptionHandler { _, throwable ->
            Log.e("AppScope", "Unhandled exception in application scope", throwable)
            try {
                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                    .recordException(throwable)
            } catch (_: Throwable) {
                // Crashlytics unavailable (no FirebaseApp): log line above stands.
            }
        }
        return CoroutineScope(SupervisorJob() + Dispatchers.IO + handler)
    }
}
