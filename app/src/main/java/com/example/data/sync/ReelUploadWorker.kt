package com.example.data.sync

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.core.security.SecureStorage
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ShopDao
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
    private val mediaStore: MediaStore,
    private val secureStorage: SecureStorage
) : CoroutineWorker(appContext, params) {

    companion object {
        const val KEY_REEL_ID = "reel_id"
        private const val TAG = "ReelUploadWorker"
        private const val MAX_RETRIES = 5
    }

    override suspend fun doWork(): Result {
        val reelId = inputData.getString(KEY_REEL_ID)
        if (reelId.isNullOrBlank()) {
            Log.e(TAG, "No reel_id in input data")
            return Result.failure()
        }

        if (runAttemptCount >= MAX_RETRIES) {
            Log.e(TAG, "Max retries reached for reel=$reelId, marking FAILED")
            shopDao.markReelOutboxFailed(reelId, "max_retries_exceeded")
            return Result.failure()
        }

        // P1.3 FIX: Look up the outbox row directly by ID so that retry attempts
        // always find the item regardless of transient state.
        val outbox = shopDao.getReelOutboxById(reelId)
        if (outbox == null) {
            // Already processed and cleaned up by a previous run or refreshReelRemoteUrls
            Log.i(TAG, "Outbox row not found for reel=$reelId — already processed")
            return Result.success()
        }

        if (outbox.status == "FAILED" && runAttemptCount > 0) {
            Log.w(TAG, "Reel=$reelId is permanently failed, aborting retry")
            return Result.failure()
        }

        Log.i(TAG, "Processing reel outbox id=$reelId attempt=$runAttemptCount status=${outbox.status}")
        shopDao.updateReelOutboxStatus(reelId, "UPLOADING")

        return try {
            val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
            if (token.isNullOrEmpty()) {
                Log.w(TAG, "No auth token — will retry later")
                shopDao.markReelOutboxRetryable(reelId, "missing_auth_token")
                return Result.retry()
            }

            // Step 1: Upload video to CDN
            val remoteVideo = mediaStore.uploadToCdn(outbox.localVideoUri)
            if (remoteVideo.isBlank()) {
                Log.w(TAG, "CDN upload returned empty URL for reel=$reelId")
                if (runAttemptCount + 1 >= MAX_RETRIES) {
                    shopDao.markReelOutboxFailed(reelId, "cdn_upload_empty_url")
                    return Result.failure()
                } else {
                    shopDao.markReelOutboxRetryable(reelId, "cdn_upload_empty_url")
                    return Result.retry()
                }
            }

            // Step 2: Create reel on backend
            val resp = aiApiService.createReelOnServer(
                com.example.data.ai.dto.CreateReelRequest(
                    id = reelId,
                    productId = outbox.productId,
                    videoUri = remoteVideo,
                    thumbnailUri = remoteVideo,
                    description = outbox.description,
                    merchantId = outbox.merchantId,
                    merchantName = outbox.merchantName
                )
            )

            if (resp.isSuccessful) {
                // Step 3: Flip local reel to visible with remote URLs
                shopDao.getReelById(reelId)?.let { local ->
                    shopDao.insertReel(
                        local.copy(
                            videoUri = remoteVideo,
                            thumbnailUri = remoteVideo,
                            isVisible = true
                        ).resolved()
                    )
                }
                shopDao.deleteReelOutbox(reelId)
                Log.i(TAG, "Reel $reelId published successfully")
                Result.success()
            } else {
                val code = resp.code()
                Log.w(TAG, "Server returned HTTP $code for reel=$reelId")
                if (code in 400..499) {
                    // Non-retryable client error (e.g. 422 moderation failure or 400 validation)
                    shopDao.markReelOutboxFailed(reelId, "client_error_$code")
                    Result.failure()
                } else {
                    // Transient server/network error (5xx)
                    if (runAttemptCount + 1 >= MAX_RETRIES) {
                        shopDao.markReelOutboxFailed(reelId, "server_error_$code")
                        Result.failure()
                    } else {
                        shopDao.markReelOutboxRetryable(reelId, "server_error_$code")
                        Result.retry()
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Exception uploading reel=$reelId: ${e.message}", e)
            if (runAttemptCount + 1 >= MAX_RETRIES) {
                shopDao.markReelOutboxFailed(reelId, e.message?.take(120) ?: "unknown_error")
                Result.failure()
            } else {
                shopDao.markReelOutboxRetryable(reelId, e.message?.take(120) ?: "unknown_error")
                Result.retry()
            }
        }
    }
}
