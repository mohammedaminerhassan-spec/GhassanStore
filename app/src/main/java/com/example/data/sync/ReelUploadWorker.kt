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
import com.example.data.repository.MediaStore
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * P1-2.5: WorkManager Worker that processes a single pending reel from the
 * Room outbox. Scheduled by ReelStore.addReelDirectly() with network
 * constraints and exponential backoff — runs as soon as the device is online
 * and retries automatically on failure, surviving app kills and reboots.
 *
 * Flow:
 *   1. Read outbox row by id (KEY_REEL_ID)
 *   2. Mark status = UPLOADING
 *   3. Upload local video to CDN via MediaStore.uploadToCdn()
 *   4. POST /api/v1/reels to backend
 *   5. Success  -> flip local ReelEntity.isVisible=true, delete outbox row
 *   6. 4xx      -> mark FAILED, return Result.failure() (won't retry)
 *   7. 5xx/net  -> mark FAILED + bump retryCount, return Result.retry()
 */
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

    override suspend fun doWork(): Result {
        ensureChannel(applicationContext)
        val reelId = inputData.getString(KEY_REEL_ID)
        if (reelId.isNullOrBlank()) {
            Log.e(TAG, "No reel_id in input data")
            return Result.failure()
        }

        // Every failure branch below already checks `attempts + 1 >= MAX_RETRIES`,
        // so this guard is unreachable and was dead code.

        // P1.3 FIX: Look up the outbox row directly by ID so that retry attempts
        // always find the item regardless of transient state.
        val outbox = shopDao.getReelOutboxById(reelId)
        if (outbox == null) {
            // Already processed and cleaned up by a previous run or refreshReelRemoteUrls
            Log.i(TAG, "Outbox row not found for reel=$reelId — already processed")
            return Result.success()
        }

        // runAttemptCount is scoped to a WorkManager request and restarts at zero
        // after a process death, while retryCount lives in the outbox row and
        // survives. Take the higher of the two so the retry budget cannot be
        // reset just by restarting the app.
        val attempts = maxOf(runAttemptCount, outbox.retryCount)

        if (outbox.status == "FAILED" && attempts > 0) {
            Log.w(TAG, "Reel=$reelId is permanently failed, aborting retry")
            return Result.failure()
        }

        Log.i(TAG, "Processing reel outbox id=$reelId attempt=$attempts status=${outbox.status}")

        // Go foreground before the long upload: WorkManager stops a plain worker at
        // roughly 10 minutes, which used to leave the row stuck in UPLOADING.
        runCatching {
            setForeground(
                androidx.work.ForegroundInfo(
                    (reelId.hashCode() and 0xFFFF) + 1,
                    androidx.core.app.NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                        .setContentTitle("جارٍ رفع الريل")
                        .setSmallIcon(android.R.drawable.stat_sys_upload)
                        .setOngoing(true)
                        .setProgress(0, 0, true)
                        .build()
                )
            )
        }.onFailure { Log.w(TAG, "setForeground failed for reel=$reelId: ${it.message}") }

        shopDao.updateReelOutboxStatus(reelId, "UPLOADING")

        return try {
            val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
            if (token.isNullOrEmpty()) {
                Log.w(TAG, "No auth token — will retry later")
                shopDao.markReelOutboxRetryable(reelId, "missing_auth_token")
                return Result.retry()
            }

            // Step 1: Upload video to CDN
            val remoteVideo = shopRepository.uploadToCdn(outbox.localVideoUri)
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

            // Step 1b: Generate + upload a real thumbnail (never the video URL itself)
            var remoteThumbnail = ""
            try {
                val thumbUri = android.net.Uri.parse(outbox.localVideoUri)
                val thumbResult = FFmpegEngine.generateThumbnail(workerContext, thumbUri, 1f)
                if (thumbResult.isSuccess) {
                    remoteThumbnail = shopRepository.uploadToCdn(thumbResult.getOrThrow().absolutePath)
                    if (remoteThumbnail.isBlank()) remoteThumbnail = ""
                }
            } catch (e: Exception) {
                Log.w(TAG, "Thumbnail gen/upload failed for reel=$reelId: ${e.message}")
            }

            // Step 2: Create reel on backend
            val resp = aiApiService.createReelOnServer(
                com.example.data.ai.dto.CreateReelRequest(
                    id = reelId,
                    productId = outbox.productId,
                    videoUri = remoteVideo,
                    thumbnailUri = remoteThumbnail,
                    description = outbox.description,
                    merchantId = outbox.merchantId,
                    merchantName = outbox.merchantName
                )
            )

            val body = resp.body()
            if (resp.isSuccessful) {
                // Step 3: Flip local reel to remote URLs. Honour the server flag: a 200
                // with pending_moderation means the backend kept is_visible=false, so
                // forcing true locally would publish a reel the server still hides.
                val serverVisible = body?.isVisible ?: true
                shopDao.getReelById(reelId)?.let { local ->
                    shopDao.insertReel(
                        local.copy(
                            videoUri = remoteVideo,
                            thumbnailUri = remoteThumbnail,
                            isVisible = serverVisible
                        ).resolved()
                    )
                }
                shopDao.deleteReelOutbox(reelId)
                Log.i(TAG, "Reel $reelId published (visible=$serverVisible)")
                Result.success()
            } else {
                val code = resp.code()
                Log.w(TAG, "Server returned HTTP $code for reel=$reelId")
                when {
                    // Already exists: an earlier attempt or the editor screen won the race.
                    code == 409 -> {
                        shopDao.getReelById(reelId)?.let { local ->
                            shopDao.insertReel(
                                local.copy(videoUri = remoteVideo, thumbnailUri = remoteThumbnail).resolved()
                            )
                        }
                        shopDao.deleteReelOutbox(reelId)
                        Log.i(TAG, "Reel $reelId already published (409), treated as success")
                        Result.success()
                    }
                    // The linked product may not have reached the server yet (it is pushed by
                    // SyncWorker, not here), so 404/425 are expected and must be retried.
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
                        shopDao.markReelOutboxRetryable(reelId, "server_error_$code")
                        Result.retry()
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
