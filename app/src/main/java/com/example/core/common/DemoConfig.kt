package com.example.core.common

/**
 * TEMPORARY testing backdoor: full offline demo login without any server.
 *
 * - Used only so the UI/UX can be reviewed before the backend is deployed.
 * - Set [ENABLED] to false (then delete this file + all demo call sites)
 *   BEFORE any Play Store / public release. A release APK with demo login
 *   must never ship.
 */
object DemoConfig {
    const val ENABLED = true
    const val TOKEN = "demo-offline-token"
    const val MERCHANT_ID = "demo-merchant-001"
}
