package com.example.data.repository
import android.content.Context
import android.net.Uri
import com.example.data.ai.dto.CompleteMediaRequestDto
import com.example.data.ai.dto.PresignMediaRequestDto
import com.example.data.ai.remote.AiApiService
import com.example.data.media.MediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
class MediaStore(
    private val context: Context,
    private val aiApiService: AiApiService,
    private val session: SessionState,
    private val storageClient: okhttp3.OkHttpClient
) {
    // Set once the backend answers 501 to presign: skip the wasted round-trip
    // on every subsequent upload in this process.
    private val presignUnavailable = java.util.concurrent.atomic.AtomicBoolean(false)
    companion object {
        const val TAG = "MediaStore"
        internal fun isTransientUploadFailure(code: Int): Boolean =
            code == 408 || code == 425 || code == 429 || code in 500..599
    }
    private sealed interface DirectOutcome {
        data object NotAvailable : DirectOutcome
        data class Done(val url: String) : DirectOutcome
        data class Failed(val reason: String) : DirectOutcome
    }
    suspend fun uploadMedia(
        fileUri: String,
        mimeType: String,
        privateMedia: Boolean = false,
        onProgress: ((Float) -> Unit)? = null,
        kind: String = "product",
        existingPresignKey: String = "",
        existingPresignSize: Long = 0L,
        onPresigned: ((objectKey: String, sizeBytes: Long) -> Unit)? = null
    ): String? = withContext(Dispatchers.IO) {
        var tempPath: String? = null
        fun discardTemp() {
            val path = tempPath ?: return
            try { java.io.File(path).delete() } catch (_: Exception) {}
            tempPath = null
        }
        try {
            if (!privateMedia && !presignUnavailable.get()) {
                when (val direct = uploadDirect(fileUri, mimeType, onProgress, kind, existingPresignKey, existingPresignSize, onPresigned)) {
                    is DirectOutcome.Done -> return@withContext direct.url
                    is DirectOutcome.Failed -> {
                        android.util.Log.w(TAG, "direct upload failed: ${direct.reason}")
                        return@withContext null
                    }
                    is DirectOutcome.NotAvailable -> {
                        android.util.Log.i(TAG, "direct upload not available, using the backend")
                    }
                }
            }
            var localPath = fileUri
            if (fileUri.startsWith("content://")) {
                localPath = MediaStorage.copyUriToPersistent(context, Uri.parse(fileUri), "upload_tmp")
                if (localPath != fileUri && java.io.File(localPath).exists()) tempPath = localPath
            }
            if (localPath.startsWith("file://")) {
                localPath = Uri.parse(localPath).path ?: localPath
            }
            // Downscale large photos before upload: multi-MB originals over weak
            // connections were timing out (backend logged 400 aborts). Images
            // above 1600px longest side are recompressed as JPEG q82 — typically
            // 5-10x smaller at indistinguishable display quality.
            var effectiveMime = mimeType
            if (mimeType.startsWith("image/")) {
                val src = java.io.File(localPath)
                if (src.exists()) {
                    downscaleImageFile(src)?.let { scaled ->
                        tempPath = scaled.absolutePath
                        localPath = scaled.absolutePath
                        effectiveMime = "image/jpeg"
                    }
                }
            }
            val file = java.io.File(localPath)
            if (!file.exists() || !file.isFile) return@withContext null
            if (file.length() <= 0L) return@withContext null
            if (file.length() > 16L * 1024L * 1024L) {
                android.util.Log.w(TAG, "backend fallback upload refused: ${file.length()} bytes > 16MB cap")
                return@withContext null
            }
            val baseBody = file.asRequestBody(effectiveMime.toMediaTypeOrNull())
            val requestFile: okhttp3.RequestBody =
                if (onProgress != null) CountingRequestBody(baseBody, onProgress) else baseBody
            val body = okhttp3.MultipartBody.Part.createFormData("file", file.name, requestFile)
            val response = aiApiService.uploadMedia(if (privateMedia) "private" else kind, body)
            if (response.isSuccessful) response.body()?.cdn_url else null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            discardTemp()
        }
    }
    private fun downscaleImageFile(source: java.io.File): java.io.File? {
        var decoded: android.graphics.Bitmap? = null
        var scaled: android.graphics.Bitmap? = null
        return try {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(source.absolutePath, bounds)
            val maxDim = 1600
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            if (maxOf(bounds.outWidth, bounds.outHeight) <= maxDim) return null
            var sample = 1
            while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > maxDim) sample *= 2
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            decoded = android.graphics.BitmapFactory.decodeFile(source.absolutePath, opts) ?: return null
            val src = decoded!!
            val scale = maxDim.toFloat() / maxOf(src.width, src.height)
            scaled = if (scale < 1f) {
                android.graphics.Bitmap.createScaledBitmap(
                    src,
                    (src.width * scale).toInt().coerceAtLeast(1),
                    (src.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else src
            val out = java.io.File(
                MediaStorage.getTempDir(context),
                "img_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(6)}.jpg"
            )
            out.outputStream().use { stream ->
                scaled!!.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, stream)
            }
            if (out.length() > 0L && out.length() < source.length()) out else {
                out.delete()
                null
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } finally {
            if (scaled != null && scaled !== decoded) scaled?.recycle()
            decoded?.recycle()
        }
    }
    private suspend fun uploadDirect(
        sourceUri: String,
        mimeType: String,
        onProgress: ((Float) -> Unit)?,
        kind: String,
        existingPresignKey: String = "",
        existingPresignSize: Long = 0L,
        onPresigned: ((objectKey: String, sizeBytes: Long) -> Unit)? = null
    ): DirectOutcome {
        if (existingPresignKey.isNotBlank() && existingPresignSize > 0L) {
            val prior = try {
                aiApiService.completeMedia(
                    CompleteMediaRequestDto(objectKey = existingPresignKey, sizeBytes = existingPresignSize)
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Error) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (prior?.isSuccessful == true) {
                val url = prior.body()?.cdnUrl?.takeIf { it.isNotBlank() }
                if (url != null) return DirectOutcome.Done(url)
            }
        }
        var size = remoteSizeOf(sourceUri)
        var streamUri: Uri? = null
        var tempPath: String? = null
        fun discardTemp() {
            val path = tempPath ?: return
            try { java.io.File(path).delete() } catch (_: Exception) {}
            tempPath = null
        }
        if (size == null && sourceUri.startsWith("content://")) {
            val copied = MediaStorage.copyUriToPersistent(context, Uri.parse(sourceUri), "upload_tmp")
            if (copied != sourceUri && java.io.File(copied).exists()) {
                tempPath = copied
                size = java.io.File(copied).length().takeIf { it > 0L }
            }
        } else if (size == null && sourceUri.startsWith("file://")) {
            size = Uri.parse(sourceUri).path?.let { java.io.File(it).length() }?.takeIf { it > 0L }
        }
        if (size == null || size <= 0L) {
            discardTemp()
            return DirectOutcome.NotAvailable
        }
        if (sourceUri.startsWith("content://") && tempPath == null) streamUri = Uri.parse(sourceUri)
        val presign = try {
            aiApiService.presignMedia(
                PresignMediaRequestDto(
                    type = kind,
                    kind = kind,
                    contentType = mimeType,
                    sizeBytes = size
                )
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            discardTemp()
            throw e
        } catch (e: Error) {
            discardTemp()
            throw e
        } catch (t: Throwable) {
            discardTemp()
            return DirectOutcome.NotAvailable
        }
        if (presign.code() == 501) { presignUnavailable.set(true); discardTemp(); return DirectOutcome.NotAvailable }
        if (!presign.isSuccessful) {
            discardTemp()
            return if (isTransientUploadFailure(presign.code())) {
                DirectOutcome.NotAvailable
            } else {
                DirectOutcome.Failed("presign ${presign.code()}")
            }
        }
        val signed = presign.body() ?: run {
            discardTemp()
            return DirectOutcome.Failed("presign returned no body")
        }
        if (signed.uploadUrl.isBlank() || signed.objectKey.isBlank()) {
            discardTemp()
            return DirectOutcome.Failed("presign returned an incomplete url")
        }
        if (size > signed.maxBytes && signed.maxBytes > 0L) {
            discardTemp()
            return DirectOutcome.Failed("file is larger than the signed limit (${signed.maxBytes})")
        }
        runCatching { onPresigned?.invoke(signed.objectKey, size) }
        val contentType = signed.contentType.ifBlank { mimeType }
        val baseBody: okhttp3.RequestBody = if (streamUri != null) {
            StreamingUriRequestBody(context, streamUri, contentType, size)
        } else {
            val path = tempPath ?: sourceUri.removePrefix("file://")
            java.io.File(path).asRequestBody(contentType.toMediaTypeOrNull())
        }
        val requestBody: okhttp3.RequestBody =
            if (onProgress != null) CountingRequestBody(baseBody, onProgress) else baseBody
        val request = Request.Builder()
            .url(signed.uploadUrl)
            .put(requestBody)
            .header("Content-Type", contentType)
            .header("Cache-Control", "public, max-age=31536000, immutable")
            .build()
        try {
            storageClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    discardTemp()
                    return if (isTransientUploadFailure(response.code)) {
                        DirectOutcome.NotAvailable
                    } else {
                        DirectOutcome.Failed("put ${response.code}")
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            discardTemp()
            throw e
        } catch (e: Error) {
            discardTemp()
            throw e
        } catch (t: Throwable) {
            discardTemp()
            return DirectOutcome.NotAvailable
        }
        discardTemp()
        var completed: retrofit2.Response<com.example.data.ai.dto.CompleteMediaResponseDto>? = null
        var completeAttempts = 0
        while (completed == null && completeAttempts < 3) {
            completeAttempts++
            completed = try {
                aiApiService.completeMedia(
                    CompleteMediaRequestDto(objectKey = signed.objectKey, sizeBytes = size)
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (completeAttempts >= 3) return DirectOutcome.NotAvailable
                kotlinx.coroutines.delay(600L * completeAttempts)
                null
            }
            if (completed != null && !completed!!.isSuccessful &&
                isTransientUploadFailure(completed!!.code()) && completeAttempts < 3) {
                val retryAfterMs = parseRetryAfterSeconds(completed!!.headers())
                    ?.times(1000L) ?: 0L
                completed = null
                kotlinx.coroutines.delay(maxOf(600L * completeAttempts, retryAfterMs))
            }
        }
        val completedResp = completed ?: return DirectOutcome.NotAvailable
        if (!completedResp.isSuccessful) {
            return if (isTransientUploadFailure(completedResp.code())) {
                DirectOutcome.NotAvailable
            } else {
                DirectOutcome.Failed("complete ${completedResp.code()}")
            }
        }
        val url = completedResp.body()?.cdnUrl?.takeIf { it.isNotBlank() } ?: signed.publicUrl
        if (url.isBlank()) return DirectOutcome.Failed("complete returned no url")
        return DirectOutcome.Done(url)
    }
    private fun remoteSizeOf(uri: String): Long? = try {
        val parsed = Uri.parse(uri)
        when (parsed.scheme) {
            "content" -> context.contentResolver.openFileDescriptor(parsed, "r")
                ?.use { it.statSize }?.takeIf { it > 0L }
            "file" -> parsed.path?.let { java.io.File(it).length() }?.takeIf { it > 0L }
            null -> uri.takeIf { it.startsWith("/") }?.let { java.io.File(it).length() }?.takeIf { it > 0L }
            else -> null
        }
    } catch (t: Throwable) {
        null
    }
    suspend fun uploadToCdn(
        localUri: String,
        kind: String = "product",
        onProgress: ((Float) -> Unit)? = null,
        existingPresignKey: String = "",
        existingPresignSize: Long = 0L,
        onPresigned: ((objectKey: String, sizeBytes: Long) -> Unit)? = null
    ): String {
        if (localUri.isBlank()) return ""
        if (isRemoteUri(localUri)) return localUri
        val mime = detectMimeType(localUri)
        if (mime.isBlank()) {
            android.util.Log.w(TAG, "unsupported media, refusing to upload: $localUri")
            return ""
        }
        return uploadMedia(
            localUri, mime, privateMedia = false, onProgress = onProgress, kind = kind,
            existingPresignKey = existingPresignKey, existingPresignSize = existingPresignSize,
            onPresigned = onPresigned
        )
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("/uploads/") }
            ?: ""
    }
    private class StreamingUriRequestBody(
        private val context: Context,
        private val uri: Uri,
        private val mimeType: String,
        private val length: Long
    ) : okhttp3.RequestBody() {
        override fun contentType(): okhttp3.MediaType? = mimeType.toMediaTypeOrNull()
        override fun contentLength(): Long = length
        override fun writeTo(sink: okio.BufferedSink) {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw java.io.IOException("cannot open $uri")
            input.use { stream ->
                val buffer = ByteArray(64 * 1024)
                var remaining = length
                while (true) {
                    // Never write more than the declared contentLength: OkHttp rejects
                    // bodies longer than declared (ProtocolException). If the source
                    // stream is longer than length, truncate at length.
                    if (length > 0 && remaining <= 0) break
                    val wanted =
                        if (length > 0) minOf(buffer.size.toLong(), remaining).toInt() else buffer.size
                    val read = stream.read(buffer, 0, wanted)
                    if (read <= 0) break
                    sink.write(buffer, 0, read)
                    if (length > 0) remaining -= read
                }
                if (length > 0 && remaining > 0) throw java.io.IOException("stream ended $remaining bytes early")
            }
        }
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
        sniffMagicMimeType(uri)?.let { return it }
        if (!uri.startsWith("content://")) return ""
        val resolved = runCatching {
            context.contentResolver.getType(Uri.parse(uri))
        }.getOrNull().orEmpty()
        return if (resolved.isBlank() || resolved == "application/octet-stream") "" else resolved
    }
    private fun sniffMagicMimeType(uri: String): String? = try {
        val stream: java.io.InputStream? = when {
            uri.startsWith("content://") -> context.contentResolver.openInputStream(Uri.parse(uri))
            uri.startsWith("file://") -> java.io.File(Uri.parse(uri).path ?: return null).inputStream()
            uri.startsWith("/") -> java.io.File(uri).inputStream()
            else -> null
        }
        stream?.use { input ->
            val header = ByteArray(16)
            val read = input.read(header)
            if (read < 4) return@use null
            fun ascii(offset: Int, len: Int): String =
                String(header, offset, minOf(len, read - offset), Charsets.US_ASCII)
            when {
                read >= 12 && ascii(4, 4) == "ftyp" -> "video/mp4"
                header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() -> "image/jpeg"
                read >= 8 && header[0] == 0x89.toByte() && ascii(1, 3) == "PNG" -> "image/png"
                ascii(0, 4) == "GIF8" -> "image/gif"
                read >= 12 && ascii(0, 4) == "RIFF" && ascii(8, 4) == "WEBP" -> "image/webp"
                ascii(0, 3) == "ID3" -> "audio/mpeg"
                ascii(0, 4) == "OggS" -> "audio/ogg"
                else -> null
            }
        }
    } catch (e: Error) {
        throw e
    } catch (_: Exception) {
        null
    }
    suspend fun createReelOnServer(
        reelId: String,
        productId: String,
        videoUrl: String,
        description: String,
        thumbnailUrl: String = videoUrl,
        audioUrl: String = "",
        moderationFrameUrls: List<String> = emptyList()
    ): Boolean = createReelOnServerDetailed(
        reelId, productId, videoUrl, description, thumbnailUrl, audioUrl, moderationFrameUrls
    ).first in 200..299
    suspend fun createReelOnServerDetailed(
        reelId: String,
        productId: String,
        videoUrl: String,
        description: String,
        thumbnailUrl: String = videoUrl,
        audioUrl: String = "",
        moderationFrameUrls: List<String> = emptyList()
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
                    merchantName = user?.name ?: "",
                    moderationFrameUrls = moderationFrameUrls.take(3)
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
