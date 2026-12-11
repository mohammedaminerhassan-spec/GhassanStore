package com.example.core.di

import okhttp3.Interceptor
import okhttp3.logging.HttpLoggingInterceptor

/**
 * Debug-only HTTP logging factory (agreed split-source-set design).
 * Main source set must never reference HttpLoggingInterceptor directly so
 * release builds ship no logging code at all.
 */
object LoggingInterceptors {
    fun create(): Interceptor = HttpLoggingInterceptor().apply {
        level = HttpLoggingInterceptor.Level.HEADERS
        redactHeader("Authorization")
    }
}
