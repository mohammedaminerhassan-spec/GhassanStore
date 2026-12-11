package com.example.core.di

import okhttp3.Interceptor

/**
 * Release stub for the debug HTTP logging factory (split-source-set design).
 * Returns null so NetworkModule adds no logging interceptor in release.
 */
object LoggingInterceptors {
    fun create(): Interceptor? = null
}
