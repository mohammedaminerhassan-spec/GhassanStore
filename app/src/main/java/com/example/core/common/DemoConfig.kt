package com.example.core.common

import com.example.BuildConfig

object DemoConfig {
    const val ENABLED = false
    const val TOKEN = "demo-offline-token"
    const val MERCHANT_ID = "demo-merchant-001"

    fun isDemoAllowed(): Boolean = ENABLED && BuildConfig.DEBUG
}
