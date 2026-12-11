package com.example.data.media
import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
object MediaStorage {
    fun getDownloadsDir(context: Context): File =
        getOrCreate(File(context.filesDir, "downloads"))
    fun getExportsDir(context: Context): File =
        getOrCreate(File(context.filesDir, "exports"))
    fun getThumbnailsDir(context: Context): File =
        getOrCreate(File(context.cacheDir, "thumbnails"))
    fun getAiDir(context: Context): File =
        getOrCreate(File(context.filesDir, "ai_media"))
    fun getTempDir(context: Context): File =
        getOrCreate(File(context.cacheDir, "temp"))
    fun getProductMediaDir(context: Context): File =
        getOrCreate(File(context.filesDir, "product_media"))
    fun getReelMediaDir(context: Context): File =
        getOrCreate(File(context.filesDir, "reel_media"))
    fun copyUriToPersistent(context: Context, sourceUri: Uri, prefix: String = "media"): String {
        val ext = getExtensionFromUri(context, sourceUri)
        val fileName = "${prefix}_${System.currentTimeMillis()}_${sourceUri.hashCode()}_${java.util.UUID.randomUUID().toString().take(8)}.$ext"
        val dir = when {
            prefix.startsWith("product") -> getProductMediaDir(context)
            prefix == "upload_tmp" -> getTempDir(context)
            else -> getReelMediaDir(context)
        }
        val destFile = File(dir, fileName)
        // M-16: write to a temp sibling and rename into place. The old
        // direct write left a truncated file at the final path if the
        // process died or the copy threw mid-stream — and the returned
        // path (when the failure was silent) pointed handlers at corrupt
        // media. Same-dir rename is atomic on this filesystem.
        // Signature deliberately unchanged (String): G's ProductStore
        // callers expect the existing fallback-to-source-URI contract;
        // only the write atomicity changes here.
        val tmpFile = File(dir, "$fileName.tmp.${java.util.UUID.randomUUID().toString().take(8)}")
        try {
            val inputStream = context.contentResolver.openInputStream(sourceUri)
                ?: return sourceUri.toString()
            inputStream.use { input ->
                FileOutputStream(tmpFile).use { output -> input.copyTo(output) }
            }
            if (tmpFile.length() == 0L) {
                tmpFile.delete()
                return sourceUri.toString()
            }
            if (!tmpFile.renameTo(destFile)) {
                tmpFile.delete()
                return sourceUri.toString()
            }
            return destFile.absolutePath
        } catch (e: Exception) {
            try { if (tmpFile.exists()) tmpFile.delete() } catch (_: Exception) {}
            return sourceUri.toString()
        }
    }
    private fun getExtensionFromUri(context: Context, uri: Uri): String {
        try {
            if (uri.scheme == "content") {
                context.contentResolver.query(
                    uri,
                    arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (nameIndex != -1) {
                            val name = cursor.getString(nameIndex)
                            val ext = name?.substringAfterLast('.', "")
                            if (!ext.isNullOrBlank() && ext.length in 2..5 && !ext.contains("/")) {
                                return ext.lowercase()
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        val pathExt = uri.lastPathSegment?.substringAfterLast('.', "")
        if (!pathExt.isNullOrBlank() && pathExt.length in 2..5 && !pathExt.contains("/")) {
            return pathExt.lowercase()
        }
        val mimeType = try { context.contentResolver.getType(uri) } catch (_: Exception) { null }
        return when {
            mimeType?.startsWith("video/") == true -> {
                when (mimeType) {
                    "video/mp4" -> "mp4"
                    "video/webm" -> "webm"
                    "video/3gpp" -> "3gp"
                    else -> "mp4"
                }
            }
            mimeType?.startsWith("image/") == true -> {
                when (mimeType) {
                    "image/jpeg", "image/jpg" -> "jpg"
                    "image/png" -> "png"
                    "image/webp" -> "webp"
                    else -> "jpg"
                }
            }
            mimeType?.startsWith("audio/") == true -> {
                when (mimeType) {
                    "audio/mpeg" -> "mp3"
                    "audio/aac" -> "aac"
                    "audio/mp4", "audio/m4a" -> "m4a"
                    else -> "mp3"
                }
            }
            else -> {
                if (!mimeType.isNullOrBlank()) {
                    android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)?.lowercase() ?: "jpg"
                } else "jpg"
            }
        }
    }
    // L-6: clearCache() deleted — zero callers in app/src/main (grep-proof).
    // trimAgedCache() below is the retained cache-aging path.
    fun trimAgedCache(context: Context, maxAgeDays: Int = 3) {
        try {
            val cutoff = System.currentTimeMillis() - maxAgeDays * 24L * 60L * 60L * 1000L
            // Product/reel media may still be referenced by offline drafts or
            // upload outbox rows. A generic age-based sweeper cannot tell which
            // files are still live, so expire only disposable caches here.
            // Persistent media needs reference-aware cleanup.
            listOf(
                getTempDir(context),
                getThumbnailsDir(context)
            ).forEach { dir ->
                dir.walkTopDown().filter { it.isFile && it.lastModified() < cutoff }.forEach {
                    try { it.delete() } catch (_: Exception) {}
                }
            }
            // M-16: sweep orphaned copy temps (process death mid-copy
            // leaves "*.tmp.*" behind forever). Only temp artifacts are
            // swept here — reference-aware sweeping of persistent
            // product/reel media stays with the outbox owners (G).
            // 1-hour grace so an in-flight copy is never deleted under
            // its writer.
            val tmpCutoff = System.currentTimeMillis() - 60L * 60L * 1000L
            listOf(getTempDir(context), getProductMediaDir(context), getReelMediaDir(context))
                .forEach { dir ->
                    dir.listFiles()
                        ?.filter { it.isFile && it.name.contains(".tmp.") && it.lastModified() < tmpCutoff }
                        ?.forEach { try { it.delete() } catch (_: Exception) {} }
                }
        } catch (_: Exception) {}
    }
    // L-6: totalUsedBytes() deleted — zero callers in app/src/main
    // (grep-proof). deleteRecursive() was only used by the deleted
    // clearCache(), so it goes with it.
    private fun getOrCreate(dir: File): File {
        if (!dir.exists()) dir.mkdirs()
        return dir
    }
}
