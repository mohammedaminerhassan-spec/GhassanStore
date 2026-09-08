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
        val fileName = "${prefix}_${System.currentTimeMillis()}_${sourceUri.hashCode()}.$ext"
        val dir = when {
            prefix.startsWith("product") -> getProductMediaDir(context)
            prefix == "upload_tmp" -> getTempDir(context)
            else -> getReelMediaDir(context)
        }
        val destFile = File(dir, fileName)
        try {
            val inputStream = context.contentResolver.openInputStream(sourceUri)
                ?: return sourceUri.toString()
            inputStream.use { input ->
                FileOutputStream(destFile).use { output -> input.copyTo(output) }
            }
            if (destFile.length() == 0L) {
                destFile.delete()
                return sourceUri.toString()
            }
            return destFile.absolutePath
        } catch (e: Exception) {
            if (destFile.exists()) destFile.delete()
            return sourceUri.toString()
        }
    }

    private fun getExtensionFromUri(context: Context, uri: Uri): String {
        val mimeType = context.contentResolver.getType(uri)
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
                    else -> "mp3"
                }
            }
            else -> "bin"
        }
    }

    fun clearCache(context: Context) {
        deleteRecursive(getTempDir(context))
        deleteRecursive(getThumbnailsDir(context))
        getTempDir(context)
        getThumbnailsDir(context)
    }

    /**
     * P4 FIX: تقليم الملفات العابرة (temp/thumbnails) الأقدم من [maxAgeDays]
     * للحد من التضخم التدريجي. ملفات المستخدم (product/reel/exports/ai) لا
     * تُمس أبداً هنا — حذفها فقدان بيانات. يُستدعى من SyncWorker الدوري.
     */
    fun trimAgedCache(context: Context, maxAgeDays: Int = 3) {
        try {
            val cutoff = System.currentTimeMillis() - maxAgeDays * 24L * 60L * 60L * 1000L
            listOf(getTempDir(context), getThumbnailsDir(context)).forEach { dir ->
                dir.walkTopDown().filter { it.isFile && it.lastModified() < cutoff }.forEach {
                    try { it.delete() } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
    }

    fun totalUsedBytes(context: Context): Long {
        return listOf(
            getDownloadsDir(context),
            getExportsDir(context),
            getThumbnailsDir(context),
            getAiDir(context),
            getTempDir(context),
            getProductMediaDir(context),
            getReelMediaDir(context)
        ).sumOf { it.walkTopDown().filter { f -> f.isFile }.sumOf { f -> f.length() } }
    }

    private fun getOrCreate(dir: File): File {
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun deleteRecursive(dir: File) {
        if (dir.isDirectory) {
            dir.listFiles()?.forEach { deleteRecursive(it) }
        }
        dir.delete()
    }
}
