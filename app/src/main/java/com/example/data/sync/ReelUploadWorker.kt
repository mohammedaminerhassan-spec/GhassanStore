package com.example.data.sync
import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.core.security.SecureStorage
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ShopDao
import com.example.data.media.FFmpegEngine
import com.example.data.media.MediaStorage
import com.example.data.repository.MediaStore
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
@HiltWorker
class ReelUploadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val shopDao: ShopDao,
    private val aiApiService: AiApiService,
    private val shopRepository: com.example.data.repository.ShopRepository,
    private val secureStorage: SecureStorage
) : CoroutineWorker(appContext, params) {
    private val workerContext: Context = appContext
    companion object {
        const val KEY_REEL_ID = "reel_id"
        private const val TAG = "ReelUploadWorker"
        private const val MAX_RETRIES = 5
        private const val CHANNEL_ID = "reel_upload_progress"
        fun ensureChannel(context: Context) {
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    val mgr = context.getSystemService(android.app.NotificationManager::class.java) ?: return
                    if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                        mgr.createNotificationChannel(
                            android.app.NotificationChannel(
                                CHANNEL_ID,
                                "رفع الريل",
                                android.app.NotificationManager.IMPORTANCE_LOW
                            )
                        )
                    }
                }
            }
        }
    }
    private suspend fun cleanupUploadedLocalVideo(uri: String, reelId: String) {
        try {
            val parsed = android.net.Uri.parse(uri)
            val rawPath = when (parsed.scheme?.lowercase()) {
                "file" -> parsed.path
                null -> uri.takeIf { it.startsWith("/") }
                else -> null
            } ?: return
            val file = java.io.File(rawPath).canonicalFile
            if (!file.isFile) return
            val roots = listOf(
                MediaStorage.getReelMediaDir(workerContext),
                MediaStorage.getExportsDir(workerContext)
            ).map { it.canonicalFile.path.trimEnd(java.io.File.separatorChar) + java.io.File.separator }
            if (roots.none { file.path.startsWith(it) }) return
            val fileUri = android.net.Uri.fromFile(file).toString()
            if (listOf(uri, file.path, fileUri).any { candidate ->
                    shopDao.countReelVideoUriReferences(candidate, reelId) > 0 ||
                        shopDao.countReelOutboxUriReferences(candidate, reelId) > 0
                }) return
            file.delete()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { }
    }
    override suspend fun doWork(): Result {
        ensureChannel(applicationContext)
        val reelId = inputData.getString(KEY_REEL_ID)
        if (reelId.isNullOrBlank()) {
            Log.e(TAG, "No reel_id in input data")
            return Result.failure()
        }
        val outbox = shopDao.getReelOutboxById(reelId)
        if (outbox == null) {
            Log.i(TAG, "Outbox row not found for reel=$reelId — already processed")
            return Result.success()
        }
        val currentUserId = secureStorage.getString(SecureStorage.KEY_USER_ID, null)
        if (outbox.merchantId.isBlank() || currentUserId.isNullOrBlank() || outbox.merchantId != currentUserId) {
            shopDao.updateReelOutboxStatus(reelId, "PENDING")
            Log.i(TAG, "Deferring reel=$reelId because its owner is not the active account")
            return Result.success()
        }
        val attempts = maxOf(runAttemptCount, outbox.retryCount)
        if (outbox.status == "FAILED" && attempts > 0) {
            Log.w(TAG, "Reel=$reelId is permanently failed, aborting retry")
            return Result.failure()
        }
        Log.i(TAG, "Processing reel outbox id=$reelId attempt=$attempts status=${outbox.status}")
        runCatching {
            // targetSdk 34+ rejects a foreground service without its type.
            val fgsType = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q)
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            setForeground(
                androidx.work.ForegroundInfo(
                    (reelId.hashCode() and 0xFFFF) + 1,
                    androidx.core.app.NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                        .setContentTitle("جارٍ رفع الريل")
                        .setSmallIcon(android.R.drawable.stat_sys_upload)
                        .setOngoing(true)
                        .setProgress(0, 0, true)
                        .build(),
                    fgsType
                )
            )
        }.onFailure { Log.w(TAG, "setForeground failed for reel=$reelId: ${it.message}") }
        shopDao.updateReelOutboxStatus(reelId, "UPLOADING")
        return try {
            val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
            if (token.isNullOrEmpty()) {
                Log.w(TAG, "No auth token — will retry later")
                if (attempts + 1 >= MAX_RETRIES) {
                    shopDao.markReelOutboxFailed(reelId, "missing_auth_token")
                    return Result.failure()
                }
                shopDao.markReelOutboxRetryable(reelId, "missing_auth_token")
                return Result.retry()
            }
            val remoteVideo = shopRepository.uploadToCdn(outbox.localVideoUri, kind = "reel")
            if (remoteVideo.isBlank()) {
                Log.w(TAG, "CDN upload returned empty URL for reel=$reelId")
                if (attempts + 1 >= MAX_RETRIES) {
                    shopDao.markReelOutboxFailed(reelId, "cdn_upload_empty_url")
                    return Result.failure()
                } else {
                    shopDao.markReelOutboxRetryable(reelId, "cdn_upload_empty_url")
                    return Result.retry()
                }
            }
            var remoteThumbnail = ""
            try {
                val thumbUri = android.net.Uri.parse(outbox.localVideoUri)
                val thumbResult = FFmpegEngine.generateThumbnail(workerContext, thumbUri, 1f)
                if (thumbResult.isSuccess) {
                    val thumbFile = thumbResult.getOrThrow()
                    try {
                        remoteThumbnail = shopRepository.uploadToCdn(thumbFile.absolutePath, kind = "reel")
                    } finally {
                        // The generated thumbnail is a temp file: delete it
                        // after upload (moderation frames below already did).
                        runCatching { if (thumbFile.exists()) thumbFile.delete() }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Thumbnail gen/upload failed for reel=$reelId: ${e.message}")
            }
            val videoUri = android.net.Uri.parse(outbox.localVideoUri)
            val durationMs = FFmpegEngine.probeVideo(workerContext, videoUri)
                .getOrNull()?.durationMs ?: 0L
            val sampledFrames = FFmpegEngine.generateModerationFrames(
                workerContext, videoUri, durationMs / 1000f
            ).getOrElse {
                throw IllegalStateException("moderation frame extraction failed: ${it.message}")
            }
            val moderationFrameUrls = mutableListOf<String>()
            try {
                for (frame in sampledFrames) {
                    val frameUrl = try {
                        shopRepository.uploadToCdn(android.net.Uri.fromFile(frame).toString(), kind = "reel")
                    } finally {
                        runCatching { frame.delete() }
                    }
                    if (frameUrl.isBlank()) {
                        throw IllegalStateException("moderation frame upload returned an empty URL")
                    }
                    moderationFrameUrls += frameUrl
                }
            } finally {
                sampledFrames.forEach { runCatching { it.delete() } }
            }
            if (moderationFrameUrls.size != 3) {
                throw IllegalStateException("three moderation frames are required")
            }
            val ownerBeforePublish = secureStorage.getString(SecureStorage.KEY_USER_ID, null)
            if (ownerBeforePublish.isNullOrBlank() || ownerBeforePublish != outbox.merchantId) {
                shopDao.updateReelOutboxStatus(reelId, "PENDING")
                Log.i(TAG, "Deferring publish for reel=$reelId after account switch")
                return Result.success()
            }
            val resp = aiApiService.createReelOnServer(
                com.example.data.ai.dto.CreateReelRequest(
                    id = reelId,
                    productId = outbox.productId,
                    videoUri = remoteVideo,
                    thumbnailUri = remoteThumbnail,
                    description = outbox.description,
                    merchantId = outbox.merchantId,
                    merchantName = outbox.merchantName,
                    moderationFrameUrls = moderationFrameUrls
                )
            )
            val body = resp.body()
            if (resp.isSuccessful && body != null) {
                val serverVisible = body.isVisible
                val acceptedVideo = body.videoUri.ifBlank { remoteVideo }
                val acceptedThumbnail = body.thumbnailUri.ifBlank { remoteThumbnail }
                shopDao.getReelById(reelId)?.let { local ->
                    shopDao.insertReel(
                        local.copy(
                            videoUri = acceptedVideo,
                            thumbnailUri = acceptedThumbnail,
                            audioUri = body.audioUri,
                            description = outbox.description,
                            isVisible = serverVisible
                        ).resolved()
                    )
                }
                shopDao.deleteReelOutbox(reelId)
                cleanupUploadedLocalVideo(outbox.localVideoUri, reelId)
                Log.i(TAG, "Reel $reelId accepted by server (visible=" + serverVisible + ", moderation=" + body.moderationStatus + ")")
                Result.success()
            } else if (resp.isSuccessful) {
                if (attempts + 1 >= MAX_RETRIES) {
                    shopDao.markReelOutboxFailed(reelId, "missing_server_state")
                    Result.failure()
                } else {
                    shopDao.markReelOutboxRetryable(reelId, "missing_server_state")
                    Result.retry()
                }
            } else {
                val code = resp.code()
                Log.w(TAG, "Server returned HTTP $code for reel=$reelId")
                when {
                    code == 409 -> {
                        // Same-owner retries now return prior state as HTTP 200.
                        // A 409 therefore means the ID belongs to another record.
                        shopDao.markReelOutboxFailed(reelId, "reel_id_conflict")
                        Log.e(TAG, "Reel ID conflict for $reelId; upload was not published")
                        Result.failure()
                    }
                    code == 404 || code == 425 || code == 429 || code in 500..599 -> {
                        if (attempts + 1 >= MAX_RETRIES) {
                            shopDao.markReelOutboxFailed(reelId, "server_error_$code")
                            Result.failure()
                        } else {
                            shopDao.markReelOutboxRetryable(reelId, "server_error_$code")
                            Result.retry()
                        }
                    }
                    code in 400..499 -> {
                        shopDao.markReelOutboxFailed(reelId, "client_error_$code")
                        Result.failure()
                    }
                    else -> {
                        if (attempts + 1 >= MAX_RETRIES) {
                            shopDao.markReelOutboxFailed(reelId, "server_error_$code")
                            Result.failure()
                        } else {
                            shopDao.markReelOutboxRetryable(reelId, "server_error_$code")
                            Result.retry()
                        }
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Exception uploading reel=$reelId: ${e.message}", e)
            if (attempts + 1 >= MAX_RETRIES) {
                shopDao.markReelOutboxFailed(reelId, e.message?.take(120) ?: "unknown_error")
                Result.failure()
            } else {
                shopDao.markReelOutboxRetryable(reelId, e.message?.take(120) ?: "unknown_error")
                Result.retry()
            }
        }
    }
}
