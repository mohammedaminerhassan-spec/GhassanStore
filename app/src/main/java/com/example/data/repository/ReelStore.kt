package com.example.data.repository

import android.content.Context
import androidx.room.withTransaction
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.core.security.SecureStorage
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ReelEntity
import com.example.data.database.ReelOutboxEntity
import com.example.data.database.ShopDao
import com.example.data.sync.ReelUploadWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class ReelStore(
    private val shopDao: ShopDao,
    private val context: Context,
    private val secureStorage: SecureStorage,
    private val appScope: CoroutineScope,
    private val aiApiService: AiApiService,
    private val session: SessionState,
    private val media: MediaStore
) {

    fun getAllReels(): Flow<List<ReelEntity>> = shopDao.getAllReels()

    suspend fun insertReel(reel: ReelEntity) {
        val user = session.currentUserValue()
        shopDao.insertReel(reel)
        if (user != null) {
            val updatedUser = user.copy(reelsCount = user.reelsCount + 1)
            shopDao.insertMerchant(updatedUser)
            session.setCurrentUser(updatedUser)
        }

        // P1-2.5: If the video URI is local (offline saved), enqueue in durable outbox
        // so that ReelUploadWorker automatically publishes it when online.
        val isRemote = reel.videoUri.startsWith("http://") || reel.videoUri.startsWith("https://")
        if (!isRemote && reel.videoUri.isNotBlank()) {
            shopDao.insertReelOutbox(
                ReelOutboxEntity(
                    id = reel.id,
                    productId = reel.productId,
                    localVideoUri = reel.videoUri,
                    description = reel.description,
                    merchantId = reel.merchantId.ifBlank { user?.id ?: "" },
                    merchantName = reel.merchantName.ifBlank { user?.name ?: "" },
                    merchantAvatar = reel.merchantAvatar.ifBlank { user?.avatarUri ?: "" },
                    status = "PENDING"
                )
            )
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val uploadRequest = OneTimeWorkRequestBuilder<ReelUploadWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .setInputData(workDataOf(ReelUploadWorker.KEY_REEL_ID to reel.id))
                .addTag("reel_upload_${reel.id}")
                .build()
            WorkManager.getInstance(context).enqueue(uploadRequest)
        }
    }

    suspend fun refreshReelRemoteUrls(reelId: String, videoUri: String, thumbnailUri: String, audioUri: String) {
        val existing = try { shopDao.getReelById(reelId) } catch (_: Exception) { null } ?: return
        shopDao.insertReel(existing.copy(videoUri = videoUri, thumbnailUri = thumbnailUri, audioUri = audioUri, isVisible = true))
        try { shopDao.deleteReelOutbox(reelId) } catch (_: Exception) {}
    }

    fun getReelsByMerchant(merchantId: String): Flow<List<ReelEntity>> =
        shopDao.getReelsByMerchant(merchantId)

    suspend fun addReelDirectly(productId: String, videoUri: String, description: String) {
        val user = session.currentUserValue() ?: return
        val reelId = java.util.UUID.randomUUID().toString()

        // P1-2.5 FIX: Insert local ReelEntity immediately so the UI shows the
        // pending reel, but mark it isVisible=false until the server confirms.
        val reel = ReelEntity(
            id = reelId,
            productId = productId,
            videoUri = videoUri,
            description = description,
            viewsCount = 0,
            likesCount = 0,
            merchantId = user.id,
            merchantName = user.name,
            merchantAvatar = user.avatarUri,
            isVisible = false  // hidden until server confirms publication
        )
        shopDao.insertReel(reel)

        // Write to durable outbox — survives app kill, process restart, reboot.
        shopDao.insertReelOutbox(
            ReelOutboxEntity(
                id = reelId,
                productId = productId,
                localVideoUri = videoUri,
                description = description,
                merchantId = user.id,
                merchantName = user.name,
                merchantAvatar = user.avatarUri,
                status = "PENDING"
            )
        )

        // Schedule WorkManager upload with network constraint + exponential backoff.
        // This replaces the old fire-and-forget appScope.launch which was lost on
        // app kill and had no retry mechanism.
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val uploadRequest = OneTimeWorkRequestBuilder<ReelUploadWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(workDataOf(ReelUploadWorker.KEY_REEL_ID to reelId))
            .addTag("reel_upload_$reelId")
            .build()
        WorkManager.getInstance(context).enqueue(uploadRequest)

        val updatedUser = user.copy(reelsCount = user.reelsCount + 1)
        shopDao.insertMerchant(updatedUser)
        session.setCurrentUser(updatedUser)
    }

    suspend fun retryReelUpload(reelId: String) {
        shopDao.resetReelOutboxToPending(reelId)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val uploadRequest = OneTimeWorkRequestBuilder<ReelUploadWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(workDataOf(ReelUploadWorker.KEY_REEL_ID to reelId))
            .addTag("reel_upload_$reelId")
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "reel_upload_$reelId",
            ExistingWorkPolicy.REPLACE,
            uploadRequest
        )
    }

    suspend fun softDeleteReel(reelId: String) {

        val deletedOnServer = try {
            aiApiService.deleteReelOnServer(reelId).isSuccessful
        } catch (_: Exception) { false }
        if (!deletedOnServer) return
        shopDao.softDeleteReel(reelId)
    }

    suspend fun updateReelDescription(reelId: String, newDescription: String) {
        val existing = try { shopDao.getReelById(reelId) } catch (_: Exception) { null } ?: return
        shopDao.insertReel(existing.copy(description = newDescription))
        // Best-effort server sync
        appScope.launch(Dispatchers.IO) {
            try {
                aiApiService.updateReelDescription(reelId, mapOf("description" to newDescription))
            } catch (_: Exception) { }
        }
    }


    suspend fun reportReelView(reelId: String): Boolean = withContext(Dispatchers.IO) {
        if (reelId.isBlank()) return@withContext false
        return@withContext try {
            val resp = aiApiService.reportReelView(reelId)
            if (resp.isSuccessful) {
                val local = shopDao.getReelById(reelId)
                if (local != null) shopDao.updateReelViews(reelId, local.viewsCount + 1)
                true
            } else false
        } catch (_: Exception) { false }
    }

    suspend fun syncReelsFromServer(maxPages: Int = 20 ): Boolean = withContext(Dispatchers.IO) {
        try {

            val localIds = shopDao.getAllReelsSync(limit = 1000).map { it.id }.toSet().toMutableSet()

            var cursor: String? = null
            var pageCount = 0
            var hasMore = true
            while (hasMore && pageCount++ < maxPages) {
                val response = try {
                    aiApiService.getReels(page = null, limit = 100, cursor = cursor)
                } catch (e: java.io.IOException) {
                    return@withContext false
                }
                if (!response.isSuccessful) {
                    return@withContext false
                }
                val serverReels = response.body() ?: break
                if (serverReels.isEmpty()) break
                val db = com.example.data.database.ShopDatabase.getDatabase(context)
                db.withTransaction {
                    for (dto in serverReels) {
                        if (dto.id !in localIds) {
                            shopDao.insertReel(
                                com.example.data.database.ReelEntity(
                                    id = dto.id,
                                    productId = dto.productId,
                                    videoUri = dto.videoUri,
                                    thumbnailUri = dto.thumbnailUri,
                                    audioUri = dto.audioUri,
                                    description = dto.description,
                                    viewsCount = dto.viewsCount,
                                    likesCount = dto.likesCount,
                                    merchantId = dto.merchantId,
                                    merchantName = dto.merchantName,
                                    merchantAvatar = dto.merchantAvatar,
                                    isVisible = dto.isVisible,
                                    dateAdded = if (dto.dateAdded != 0L) dto.dateAdded else System.currentTimeMillis()
                                ).resolved()
                            )
                            localIds.add(dto.id)
                        } else {
                            val ex = shopDao.getReelById(dto.id)
                            if (ex != null) shopDao.insertReel(ex.copy(
                                videoUri = dto.videoUri, thumbnailUri = dto.thumbnailUri, audioUri = dto.audioUri,
                                description = dto.description, viewsCount = dto.viewsCount, likesCount = dto.likesCount,
                                isVisible = dto.isVisible
                            ).resolved())
                        }
                    }
                }

                val (nextCursor, more) = parseCursorHeaders(response.headers())
                cursor = nextCursor
                hasMore = more && cursor != null && serverReels.isNotEmpty()
                session.storeCursor("reels", cursor)
                if (!hasMore) break
                kotlinx.coroutines.delay(50)
            }
            true
        } catch (e: java.io.IOException) { false }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
    }
}
