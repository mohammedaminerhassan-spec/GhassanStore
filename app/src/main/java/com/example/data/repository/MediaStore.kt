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
        } catch (_: Exception) {
            null
        } finally {
            tempPath?.let { runCatching { java.io.File(it).delete() } }
        }
    }

    suspend fun uploadToCdn(localUri: String, onProgress: ((Float) -> Unit)? = null): String {
        if (localUri.isBlank() || isRemoteUri(localUri)) return localUri
        val mime = when {
            localUri.endsWith(".mp4") || localUri.endsWith(".webm") -> "video/mp4"
            localUri.endsWith(".png") -> "image/png"
            localUri.endsWith(".webp") -> "image/webp"
            localUri.endsWith(".mp3") || localUri.endsWith(".aac") || localUri.endsWith(".m4a") -> "audio/mpeg"
            else -> "image/jpeg"
        }
        val direct = runCatching {
            CloudinaryUploader.uploadPublicFile(
                context, localUri, mime, onProgress
            )
        }.getOrNull()?.takeIf { it.startsWith("https://res.cloudinary.com/") }
        if (direct != null) return direct
        return uploadMedia(localUri, mime, privateMedia = false, onProgress = onProgress) ?: localUri
    }

    suspend fun createReelOnServer(
        reelId: String,
        productId: String,
        videoUrl: String,
        description: String,
        thumbnailUrl: String = videoUrl,
        audioUrl: String = ""
    ): Boolean = withContext(Dispatchers.IO) {
        if (reelId.isBlank() || videoUrl.isBlank()) return@withContext false
        return@withContext try {
            val user = session.currentUserValue()
            val resp = aiApiService.createReelOnServer(
                com.example.data.ai.dto.CreateReelRequest(
                    id = reelId,
                    productId = productId,
                    videoUri = videoUrl,
                    description = description,
                    merchantId = user?.id ?: "",
                    merchantName = user?.name ?: ""
                )
            )
            resp.isSuccessful
        } catch (_: Exception) {
            false
        }
    }
}
