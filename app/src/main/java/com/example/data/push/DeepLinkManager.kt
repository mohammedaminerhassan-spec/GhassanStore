package com.example.data.push

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// ─────────────────────────────────────────────────────────────────────────
// Deep-link bus: FCM notification tap (MainActivity intent) -> AppNavigation.
// Single-shot: AppNavigation consumes via consume() after navigating.
// ─────────────────────────────────────────────────────────────────────────
object DeepLinkManager {
    sealed class Target {
        data class Follow(val userId: String) : Target()
        data class Reel(val reelId: String) : Target()
        data class Product(val productId: String) : Target()
        data class Chat(val conversationId: String) : Target()
    }

    private val _pending = MutableStateFlow<Target?>(null)
    val pending: StateFlow<Target?> = _pending.asStateFlow()

    fun post(target: Target) { _pending.value = target }

    fun consume(): Target? {
        val t = _pending.value
        _pending.value = null
        return t
    }
}
