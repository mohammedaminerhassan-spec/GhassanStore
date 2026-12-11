package com.example.data.sync
import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.core.security.SecureStorage
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ShopDao
import com.example.data.media.ReelVideoTranscoder
import com.example.data.media.MediaStorage
import com.example.data.repository.MediaStore
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.launch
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
    private val progressScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )
    companion object {
        const val KEY_REEL_ID = "reel_id"
        private const val TAG = "ReelUploadWorker"
        // G-26: dozens of attempts — WorkManager exponential backoff spaces
        // them over hours/days; FAILED is reserved for permanent classes.
        private const val MAX_RETRIES = 30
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
        // G-06: never publish against a still-local product id — the remap
        // in SyncStore re-enqueues with replace=true once it exists server-side.
        if (outbox.productId.startsWith("local_")) {
            shopDao.updateReelOutboxStatus(reelId, "PENDING")
            Log.i(TAG, "Deferring reel=$reelId until product ${outbox.productId} is created server-side")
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
            val token = com.example.core.security.TokenStore.getToken()
                ?: secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
            if (token.isNullOrEmpty()) {
                Log.w(TAG, "No auth token — will retry later")
                if (attempts + 1 >= MAX_RETRIES) {
                    shopDao.markReelOutboxFailed(reelId, "missing_auth_token")
                    return Result.failure()
                }
                shopDao.markReelOutboxRetryable(reelId, "missing_auth_token")
                return Result.retry()
            }
            // G-07/G-27: progress heartbeats refresh updatedAt (stale-sweep
            // only fires on true stalls); presign persisted before each PUT.
            var lastHeartbeatPct = -1
            val remoteVideo = shopRepository.uploadToCdn(
                outbox.localVideoUri, kind = "reel",
                onProgress = { pct ->
                    val whole = (pct * 100f).toInt()
                    if (whole != lastHeartbeatPct) {
                        lastHeartbeatPct = whole
                        progressScope.launch {
                            try { shopDao.updateReelOutboxStatus(reelId, "UPLOADING") } catch (_: Exception) {}
                        }
                    }
                },
                existingPresignKey = outbox.presignObjectKey,
                existingPresignSize = outbox.presignSizeBytes,
                onPresigned = { key, size ->
                    progressScope.launch {
                        try { shopDao.updateReelOutboxPresign(reelId, key, size) } catch (_: Exception) {}
                    }
                }
            )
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
                val thumbResult = ReelVideoTranscoder.generateThumbnail(workerContext, thumbUri, 1f)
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
                try { shopDao.updateReelOutboxFailureReason(reelId, "thumbnail: ${e.message?.take(80)}") } catch (_: Exception) {}
            }
            val videoUri = android.net.Uri.parse(outbox.localVideoUri)
            val durationMs = ReelVideoTranscoder.probeVideo(workerContext, videoUri)
                .getOrNull()?.durationMs ?: 0L
            // M-10: primary 3-frame sampler, with explicit-timestamp fallback
            // (probe duration 0 / too-short sources still yield frames).
            val sampledFrames = ReelVideoTranscoder.generateModerationFrames(
                workerContext, videoUri, durationMs / 1000f
            ).getOrElse { primaryError ->
                val fallback = mutableListOf<java.io.File>()
                for (t in listOf(0.05f, 1f, 2f)) {
                    val frame = ReelVideoTranscoder.generateThumbnailSmall(workerContext, videoUri, t).getOrNull()
                    if (frame != null && frame.isFile && frame.length() > 0L) fallback += frame
                    if (fallback.size >= 3) break
                }
                if (fallback.isEmpty()) {
                    throw IllegalStateException("moderation frame extraction failed: ${primaryError.message}")
                }
                fallback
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
            // M-10: pad short samples by repeating the first frame URL (the
            // server reviews content, not frame distinctness) instead of
            // failing an otherwise-uploadable reel.
            while (moderationFrameUrls.size < 3 && moderationFrameUrls.isNotEmpty()) {
                moderationFrameUrls += moderationFrameUrls.first()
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
                    // G-06: 401/403 are transient auth states, never permanent.
                    code == 401 || code == 403 || code == 404 || code == 425 || code == 429 || code in 500..599 -> {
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
