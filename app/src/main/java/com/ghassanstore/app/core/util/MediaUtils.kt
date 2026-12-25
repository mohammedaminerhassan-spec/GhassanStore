package com.ghassanstore.app.core.util
import com.ghassanstore.app.BuildConfig
import android.os.Environment
import java.io.File
object MediaUtils {
    private val BASE: String = BuildConfig.BASE_URL.trimEnd('/')
    private val APP_PRIVATE_PREFIXES = listOf(
        File(Environment.getDataDirectory(), "data/${BuildConfig.APPLICATION_ID}").path + File.separator,
        File(Environment.getDataDirectory(), "user/0/${BuildConfig.APPLICATION_ID}").path + File.separator,
        File(Environment.getDataDirectory(), "user_de/0/${BuildConfig.APPLICATION_ID}").path + File.separator,
        "/storage/emulated/0/Android/data/${BuildConfig.APPLICATION_ID}/",
        "/storage/emulated/0/Android/media/${BuildConfig.APPLICATION_ID}/"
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
