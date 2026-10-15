package com.example.data.repository

import android.content.Context
import android.net.Uri
import com.example.data.ai.remote.AiApiService
import com.example.data.media.CloudinaryUploader
import com.example.data.media.MediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.asRequestBody

class MediaStore(
    private val context: Context,
    private val aiApiService: AiApiService,
    private val session: SessionState
) {

    private companion object {
        const val TAG = "MediaStore"
    }

    suspend fun uploadMedia(
        fileUri: String,
        mimeType: String,
        privateMedia: Boolean = false,
        onProgress: ((Float) -> Unit)? = null
    ): String? = withContext(Dispatchers.IO) {
        var tempPath: String? = null
        try {
            var localPath = fileUri
            if (fileUri.startsWith("content://")) {
                localPath = MediaStorage.copyUriToPersistent(context, Uri.parse(fileUri), "upload_tmp")
                if (localPath != fileUri && java.io.File(localPath).exists()) tempPath = localPath
            }
            if (localPath.startsWith("file://")) {
                localPath = Uri.parse(localPath).path ?: localPath
            }
            val file = java.io.File(localPath)
            if (!file.exists() || !file.isFile) return@withContext null

            val baseBody = file.asRequestBody(mimeType.toMediaTypeOrNull())
            val requestFile: okhttp3.RequestBody =
                if (onProgress != null) CountingRequestBody(baseBody, onProgress) else baseBody
            val body = okhttp3.MultipartBody.Part.createFormData("file", file.name, requestFile)

            val response = aiApiService.uploadMedia(if (privateMedia) "private" else "product", body)
            if (response.isSuccessful) response.body()?.cdn_url else null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            tempPath?.let { runCatching { java.io.File(it).delete() } }
        }
    }

    suspend fun uploadToCdn(localUri: String, onProgress: ((Float) -> Unit)? = null): String {
        if (localUri.isBlank()) return ""
        if (isRemoteUri(localUri)) return localUri
        val mime = detectMimeType(localUri)
        if (mime.isBlank()) {
            android.util.Log.w(TAG, "unsupported media, refusing to upload: $localUri")
            return ""
        }
        val direct = runCatching {
            CloudinaryUploader.uploadPublicFile(
                context, localUri, mime, onProgress
            )
        }.getOrNull()?.takeIf { it.startsWith("https://res.cloudinary.com/") }
        if (direct != null) return direct
        return uploadMedia(localUri, mime, privateMedia = false, onProgress = onProgress)
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("/uploads/") }
            ?: ""
    }

    private fun detectMimeType(uri: String): String {
        val lower = uri.lowercase()
        val byExtension = when {
            lower.endsWith(".mp4") || lower.endsWith(".m4v") -> "video/mp4"
            lower.endsWith(".webm") -> "video/webm"
            lower.endsWith(".mov") -> "video/quicktime"
            lower.endsWith(".mkv") -> "video/x-matroska"
            lower.endsWith(".3gp") -> "video/3gpp"
            lower.endsWith(".3g2") -> "video/3gpp2"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".gif") -> "image/gif"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".mp3") -> "audio/mpeg"
            lower.endsWith(".aac") -> "audio/aac"
            lower.endsWith(".m4a") -> "audio/mp4"
            lower.endsWith(".ogg") || lower.endsWith(".oga") -> "audio/ogg"
            lower.endsWith(".opus") -> "audio/opus"
            lower.endsWith(".wav") -> "audio/wav"
            else -> ""
        }
        if (byExtension.isNotEmpty()) return byExtension
        if (!uri.startsWith("content://")) return ""
        val resolved = runCatching {
            context.contentResolver.getType(Uri.parse(uri))
        }.getOrNull().orEmpty()
        return if (resolved.isBlank() || resolved == "application/octet-stream") "" else resolved
    }

    suspend fun createReelOnServer(
        reelId: String,
        productId: String,
        videoUrl: String,
        description: String,
        thumbnailUrl: String = videoUrl,
        audioUrl: String = ""
    ): Boolean = createReelOnServerDetailed(reelId, productId, videoUrl, description, thumbnailUrl, audioUrl).first in 200..299

    suspend fun createReelOnServerDetailed(
        reelId: String,
        productId: String,
        videoUrl: String,
        description: String,
        thumbnailUrl: String = videoUrl,
        audioUrl: String = ""
    ): Pair<Int, com.example.data.ai.dto.CreateReelResponseDto?> = withContext(Dispatchers.IO) {
        if (reelId.isBlank() || videoUrl.isBlank()) return@withContext (400 to null)
        try {
            val user = session.currentUserValue()
            val resp = aiApiService.createReelOnServer(
                com.example.data.ai.dto.CreateReelRequest(
                    id = reelId,
                    productId = productId,
                    videoUri = videoUrl,
                    thumbnailUri = thumbnailUrl,
                    audioUri = audioUrl,
                    description = description,
                    merchantId = user?.id ?: "",
                    merchantName = user?.name ?: ""
                )
            )
            resp.code() to resp.body()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            0 to null
        }
    }
}
