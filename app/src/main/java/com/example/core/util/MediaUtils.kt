package com.example.core.util
import com.example.BuildConfig
object MediaUtils {
    private val BASE: String = BuildConfig.BASE_URL.trimEnd('/')
    // F-57: only app-private absolute paths are converted to file:// URLs.
    // A server-supplied absolute path (merchant-controlled record) must
    // never make the client load arbitrary on-device files as imagery.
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
        // Absolute device paths (local uploads not yet synced) are files on
        // THIS device: prepending BASE turned them into
        // https://<api>/data/user/0/... requests that 404ed in nginx logs
        // and broke local product/reel thumbnails. Load app-private ones as
        // files only (F-57); anything else absolute is returned unchanged
        // rather than being resolved against the API host or the filesystem.
        if (path.startsWith("/")) {
            return if (APP_PRIVATE_PREFIXES.any { path.startsWith(it) }) "file://$path" else path
        }
        return "$BASE/$path"
    }
    fun resolveMediaUrls(csv: String): String {
        if (csv.isBlank()) return csv
        // Storage format is CSV (Room column written via joinToString(",")) —
        // a JSON migration would need a DB migration (data layer, G). Here:
        // trim entries and drop blanks so stray separators never produce an
        // empty image slot. (URLs containing commas are unsupported by the
        // CSV format itself.)
        return csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString(",") { resolveMediaUrl(it) }
    }
}
