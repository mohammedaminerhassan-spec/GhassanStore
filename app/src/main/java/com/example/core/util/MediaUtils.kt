package com.example.core.util

import com.example.BuildConfig

object MediaUtils {

    private val BASE: String = BuildConfig.BASE_URL.trimEnd('/')

    fun resolveMediaUrl(path: String): String {
        if (path.isBlank()) return path
        if (path.startsWith("http://") || path.startsWith("https://") || path.startsWith("content://") || path.startsWith("file://") || path.startsWith("android.resource://")) return path
        return if (path.startsWith("/")) "$BASE$path" else "$BASE/$path"
    }

    fun resolveMediaUrls(csv: String): String {
        if (csv.isBlank()) return csv
        return csv.split(",").joinToString(",") { resolveMediaUrl(it.trim()) }
    }
}
