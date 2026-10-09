package com.example.data.media

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.BuildConfig
import com.example.data.repository.CountingRequestBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

object CloudinaryUploader {
    private const val TAG = "CloudinaryUpload"
    private const val MAX_BYTES = 16L * 1024L * 1024L
    private const val TIMEOUT_MS = 180_000L

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(180, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    suspend fun uploadPublicFile(
        context: Context,
        localUri: String,
        mimeType: String,
        onProgress: ((Float) -> Unit)? = null
    ): String? {
        val cloud = runCatching { BuildConfig.CLOUDINARY_CLOUD_NAME }.getOrNull().orEmpty()
        val preset = runCatching { BuildConfig.CLOUDINARY_UPLOAD_PRESET }.getOrNull().orEmpty()
        if (cloud.isBlank() || cloud == "dummy") return null
        if (preset.isBlank() || preset == "dummy") return null
        if (localUri.isBlank() || localUri.startsWith("http://") || localUri.startsWith("https://")) return null
        return withTimeoutOrNull(TIMEOUT_MS) {
            withContext(Dispatchers.IO) { uploadInternal(context, localUri, mimeType, cloud, preset, onProgress) }
        }
    }

    private fun uploadInternal(
        context: Context,
        localUri: String,
        mimeType: String,
        cloud: String,
        preset: String,
        onProgress: ((Float) -> Unit)?
    ): String? {
        var tmp: File? = null
        try {
            val file: File = resolveToFile(context, localUri) ?: return null
            if (file.name.startsWith("cloudinary_tmp")) tmp = file
            if (!file.exists() || !file.isFile || file.length() <= 0L) return null
            if (file.length() > MAX_BYTES) {
                Log.w(TAG, "file too large (${file.length()}), fallback to backend")
                return null
            }
            val folder = if (mimeType.startsWith("video/")) "ghassanstore/reels" else "ghassanstore/products"
            val url = "https://api.cloudinary.com/v1_1/$cloud/auto/upload"
            val base = file.asRequestBody(mimeType.toMediaTypeOrNull())
            val counted = if (onProgress != null) CountingRequestBody(base, onProgress) else base
            val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", file.name, counted)
                .addFormDataPart("upload_preset", preset)
                .addFormDataPart("folder", folder)
                .build()
            val req = Request.Builder().url(url).post(multipart).build()
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    Log.w(TAG, "cloudinary ${resp.code}: ${text.take(200)}")
                    return null
                }
                val secure = runCatching { JSONObject(text).optString("secure_url", "") }.getOrDefault("")
                if (secure.startsWith("https://res.cloudinary.com/")) return secure
                Log.w(TAG, "unexpected cloudinary response: ${text.take(200)}")
                return null
            }
        } catch (e: Exception) {
            Log.w(TAG, "cloudinary upload failed, fallback to backend: ${e.message}")
            return null
        } finally {
            tmp?.let { runCatching { if (it.exists()) it.delete() } }
        }
    }

    private fun resolveToFile(context: Context, localUri: String): File? {
        return try {
            val parsed = runCatching { Uri.parse(localUri) }.getOrNull()
            when (parsed?.scheme?.lowercase()) {
                "content" -> {
                    val name = "cloudinary_tmp_${System.currentTimeMillis()}"
                    val out = File(context.cacheDir, name)
                    val copied = runCatching {
                        context.contentResolver.openInputStream(parsed)?.use { ins ->
                            out.outputStream().use { outs -> ins.copyTo(outs) }
                        }
                        out.length() > 0L
                    }.getOrDefault(false)
                    if (!copied) {
                        runCatching { if (out.exists()) out.delete() }
                        return null
                    }
                    out
                }
                "file" -> {
                    val p = parsed.path ?: return null
                    File(p)
                }
                null, "" -> File(localUri).takeIf { it.exists() }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }
}
