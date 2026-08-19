package com.example.data.calls

// ─────────────────────────────────────────────────────────────────────────
// Tracks whether the app is currently in the foreground.
// Used by the FCM service to decide when a heads-up notification is needed.
// ─────────────────────────────────────────────────────────────────────────
object AppForeground {
    @Volatile
    var isForeground: Boolean = false
}