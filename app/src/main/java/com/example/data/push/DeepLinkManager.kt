package com.example.data.push
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
object DeepLinkManager {
    sealed class Target {
        data class Follow(val userId: String) : Target()
        data class Reel(val reelId: String) : Target()
        data class Product(val productId: String) : Target()
        data class Chat(val conversationId: String) : Target()
        object Orders : Target()
    }
    private val _pending = MutableStateFlow<Target?>(null)
    val pending: StateFlow<Target?> = _pending.asStateFlow()
    private val consumeLock = Any()
    fun post(target: Target) {
        synchronized(consumeLock) { _pending.value = target }
    }
    fun consume(): Target? =
        // M-17: atomic take — concurrent consumers can't both win, and a
        // consume racing a post never resurrects a stale target.
        synchronized(consumeLock) {
            val taken = _pending.value
            _pending.value = null
            taken
        }
}
