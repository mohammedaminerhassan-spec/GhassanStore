package com.example.core.util
import com.example.BuildConfig
object MediaUtils {
    private val BASE: String = BuildConfig.BASE_URL.trimEnd('/')
    private val APP_PRIVATE_PREFIXES = listOf(
        "/data/data/com.example.ghassanstore/",
        "/data/user/0/com.example.ghassanstore/",
        "/data/user_de/0/com.example.ghassanstore/",
        "/storage/emulated/0/Android/data/com.example.ghassanstore/",
        "/storage/emulated/0/Android/media/com.example.ghassanstore/"
    )
    fun resolveMediaUrl(path: String): String {
        if (path.isBlank()) return path
        if (path.startsWith("http://") || path.startsWith("https://") || path.startsWith("content://") || path.startsWith("file://") || path.startsWith("android.resource://")) return path
        if (path.startsWith("/")) {
            return if (APP_PRIVATE_PREFIXES.any { path.startsWith(it) }) "file://$path" else path
        }
        return "$BASE/$path"
    }
    fun resolveMediaUrls(csv: String): String {
        if (csv.isBlank()) return csv
        return csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString(",") { resolveMediaUrl(it) }
    }
}
