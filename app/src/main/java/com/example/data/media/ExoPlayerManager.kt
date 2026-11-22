package com.example.data.media

// FIX #6: ExoPlayerManager (@Singleton class) was 100% dead code — 0 references
// anywhere in the project. ExploreScreen builds ExoPlayer instances directly inside
// DisposableEffect. The entire class has been removed to:
//   1. Shrink APK size (removed ~3 KB of unused bytecode + its Hilt binding)
//   2. Eliminate misleading infrastructure that was never wired up
//
// ReelPlayerBudget is kept — it IS actively used by ExploreScreen.kt to cap
// simultaneous active ExoPlayer instances to 3, preventing OOM on mid-range devices.
object ReelPlayerBudget {
    private val permits = kotlinx.coroutines.sync.Semaphore(3)
    suspend fun acquire() = permits.acquire()
    fun tryAcquire(): Boolean = permits.tryAcquire()
    fun release() = permits.release()
}
