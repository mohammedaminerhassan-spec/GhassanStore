package com.example.data.repository
import android.content.Context
import androidx.room.withTransaction
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import com.example.core.security.SecureStorage
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ReelEntity
import com.example.data.database.ReelOutboxEntity
import com.example.data.database.ShopDao
import com.example.data.sync.ReelUploadWorker
import com.example.data.sync.SyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
private const val REEL_PAGE_SIZE = 20

class ReelStore(
    private val shopDao: ShopDao,
    private val context: Context,
    private val secureStorage: SecureStorage,
    private val aiApiService: AiApiService,
    private val session: SessionState,
    private val media: MediaStore
) {
    private val loadMoreInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    private val feedMutex = kotlinx.coroutines.sync.Mutex()
    suspend fun resumePendingUploadsForMerchant(merchantId: String) {
        if (merchantId.isBlank()) return
        val currentOwner = secureStorage.getString(SecureStorage.KEY_USER_ID, null)
        if (currentOwner.isNullOrBlank() || currentOwner != merchantId) return
        val pending = shopDao.getPendingReelOutboxForMerchant(merchantId, limit = 100)
        val manager = SyncManager(context)
        for (item in pending) manager.enqueueReelUpload(item.id)
    }
    fun getAllReels(): Flow<List<ReelEntity>> = shopDao.getAllReels()
    fun getRecentVisibleReels(limit: Int = 300): Flow<List<ReelEntity>> =
        shopDao.getRecentVisibleReels(limit.coerceIn(1, 500))
    fun getPagedVisibleReels(): Flow<PagingData<ReelEntity>> =
        Pager(
            config = PagingConfig(
                pageSize = REEL_PAGE_SIZE,
                initialLoadSize = REEL_PAGE_SIZE,
                prefetchDistance = 10,
                enablePlaceholders = false,
                maxSize = 120
            ),
            pagingSourceFactory = { shopDao.getPagedVisibleReels() }
        ).flow
    fun observeReelById(id: String): Flow<ReelEntity?> = shopDao.observeReelById(id)
    fun observeVisibleReelCount(): Flow<Int> = shopDao.observeVisibleReelCount()
    suspend fun getReelById(id: String): ReelEntity? = shopDao.getReelById(id)
    suspend fun insertReel(reel: ReelEntity) {
        val user = session.currentUserValue()
        val isNew = shopDao.getReelById(reel.id) == null
        shopDao.insertReel(reel)
        if (user != null && isNew && reel.merchantId == user.id) {
            runCatching { shopDao.incrementMerchantReels(user.id) }
            val updatedUser = user.copy(reelsCount = user.reelsCount + 1)
            session.setCurrentUser(updatedUser)
        }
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
            SyncManager(context).enqueueReelUpload(reel.id)
        }
    }
    suspend fun refreshReelRemoteUrls(
        reelId: String,
        videoUri: String,
        thumbnailUri: String,
        audioUri: String,
        isVisible: Boolean = false
    ) {
        val existing = try { shopDao.getReelById(reelId) } catch (_: Exception) { null } ?: return
        shopDao.insertReel(existing.copy(
            videoUri = videoUri,
            thumbnailUri = thumbnailUri,
            audioUri = audioUri,
            isVisible = isVisible
        ))
        try { shopDao.deleteReelOutbox(reelId) } catch (_: Exception) {}
        SyncManager(context).cancelReelUpload(reelId)
    }
    suspend fun markReelVisible(reelId: String, visible: Boolean) {
        val existing = try { shopDao.getReelById(reelId) } catch (_: Exception) { null } ?: return
        if (existing.isVisible == visible) return
        shopDao.insertReel(existing.copy(isVisible = visible))
    }
    fun getReelsByMerchant(merchantId: String): Flow<List<ReelEntity>> =
        shopDao.getReelsByMerchant(merchantId)
    suspend fun addReelDirectly(productId: String, videoUri: String, description: String): Boolean {
        val user = session.currentUserValue() ?: return false
        if (videoUri.isBlank() || videoUri.startsWith("http://") || videoUri.startsWith("https://")) return false
        val reelId = java.util.UUID.randomUUID().toString()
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
            isVisible = false
        )
        shopDao.insertReel(reel)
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
        SyncManager(context).enqueueReelUpload(reelId)
        runCatching { shopDao.incrementMerchantReels(user.id) }
        val updatedUser = user.copy(reelsCount = user.reelsCount + 1)
        session.setCurrentUser(updatedUser)
        return true
    }
    suspend fun retryReelUpload(reelId: String) {
        shopDao.resetReelOutboxToPending(reelId)
        SyncManager(context).enqueueReelUpload(reelId, replace = true)
    }
    suspend fun softDeleteReel(reelId: String): Boolean {
        val merchantId = try { shopDao.getReelById(reelId)?.merchantId } catch (_: Exception) { null }
        val outbox = try { shopDao.getReelOutboxById(reelId) } catch (_: Exception) { null }
        val deleted = if (outbox != null) {
            SyncManager(context).cancelReelUpload(reelId)
            shopDao.deleteReelCascade(reelId)
            true
        } else {
            val deleteResponse = try {
                aiApiService.deleteReelOnServer(reelId)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
              catch (_: Exception) { null }
            if (deleteResponse?.isSuccessful == true || deleteResponse?.code() == 404) {
                SyncManager(context).cancelReelUpload(reelId)
                shopDao.deleteReelCascade(reelId)
                true
            } else false
        }
        if (!deleted) return false
        // Mirror the insert-side increment so the merchant's reel count
        // doesn't drift upward forever as reels are deleted.
        if (!merchantId.isNullOrBlank()) {
            runCatching { shopDao.decrementMerchantReels(merchantId) }
            val user = session.currentUserValue()
            if (user != null && user.id == merchantId) {
                session.setCurrentUser(user.copy(reelsCount = (user.reelsCount - 1).coerceAtLeast(0)))
            }
        }
        return true
    }
    suspend fun updateReelDescription(reelId: String, newDescription: String): Boolean =
        withContext(Dispatchers.IO) {
            if (reelId.isBlank() || newDescription.length > 2000) return@withContext false
            val existing = try { shopDao.getReelById(reelId) } catch (_: Exception) { null }
                ?: return@withContext false
            if (existing.description == newDescription) return@withContext true
            val response = try {
                aiApiService.updateReelDescription(reelId, mapOf("description" to newDescription))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                return@withContext false
            }
            if (!response.isSuccessful) return@withContext false
            val body = response.body()
            shopDao.insertReel(existing.copy(
                description = newDescription,
                isVisible = body?.isVisible ?: existing.isVisible
            ))
            true
        }
    suspend fun reportReelView(reelId: String): Boolean = withContext(Dispatchers.IO) {
        if (reelId.isBlank()) return@withContext false
        return@withContext try {
            val resp = aiApiService.reportReelView(reelId)
            if (!resp.isSuccessful) return@withContext false
            val body = resp.body() ?: return@withContext false
            if (!body.ok) return@withContext false
            if (body.deduped) return@withContext true
            val serverCount = body.viewsCount
            if (serverCount != null) {
                shopDao.updateReelViewsAtLeast(reelId, serverCount.coerceAtLeast(0))
            } else {
                shopDao.incrementReelViews(reelId)
            }
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { false }
    }
    suspend fun syncReelsFromServer(
        maxPages: Int = 1,
        preserveCursor: Boolean = false
    ): Boolean = feedMutex.withLock { syncReelsLocked(maxPages, preserveCursor) }

    private suspend fun syncReelsLocked(
        maxPages: Int = 1,
        preserveCursor: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val preserveExistingCursor = preserveCursor && session.hasCursorState("reels")
            var cursor: String? = null
            var pageCount = 0
            var hasMore = true
            val fetchedIds = mutableListOf<String>()
            var minFetchedDateAdded = Long.MAX_VALUE
            var maxFetchedDateAdded = 0L
            while (hasMore && pageCount++ < maxPages) {
                val response = try {
                    aiApiService.getReels(page = null, limit = REEL_PAGE_SIZE, cursor = cursor)
                } catch (e: java.io.IOException) {
                    return@withContext false
                }
                if (!response.isSuccessful) {
                    return@withContext false
                }
                val serverReels = response.body() ?: break
                if (serverReels.isEmpty()) {
                    if (!preserveExistingCursor) session.storeCursor("reels", null)
                    break
                }
                android.util.Log.i("ReelStore", "sync fetched=${serverReels.size} cursor=$cursor")
                upsertReelPage(serverReels)
                if (!preserveExistingCursor) {
                    fetchedIds.addAll(serverReels.mapNotNull { it.id.takeIf { id -> id.isNotBlank() } })
                    serverReels.forEach { dto ->
                        if (dto.dateAdded in 1 until minFetchedDateAdded) minFetchedDateAdded = dto.dateAdded
                        if (dto.dateAdded > maxFetchedDateAdded) maxFetchedDateAdded = dto.dateAdded
                    }
                }
                val (nextCursor, more) = parseCursorHeaders(response.headers())
                cursor = nextCursor
                hasMore = more && cursor != null && serverReels.isNotEmpty()
                if (!preserveExistingCursor) session.storeCursor("reels", if (hasMore) cursor else null)
                if (!hasMore) break
                kotlinx.coroutines.delay(50)
            }
            if (!preserveExistingCursor && fetchedIds.isNotEmpty() && minFetchedDateAdded != Long.MAX_VALUE && maxFetchedDateAdded >= minFetchedDateAdded) {
                try {
                    shopDao.deleteGhostReelsInWindow(fetchedIds.distinct(), minFetchedDateAdded, maxFetchedDateAdded)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                  catch (_: Exception) { }
            }
            true
        } catch (e: java.io.IOException) { false }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
    }
    fun hasMoreReelsPages(): Boolean = session.getStoredCursor("reels") != null
    suspend fun loadMoreReels(): Boolean = feedMutex.withLock { loadMoreReelsLocked() }

    private suspend fun loadMoreReelsLocked(): Boolean = withContext(Dispatchers.IO) {
        if (!loadMoreInFlight.compareAndSet(false, true)) return@withContext false
        try {
        val cursor = session.getStoredCursor("reels") ?: return@withContext false
        try {
            val response = aiApiService.getReels(page = null, limit = REEL_PAGE_SIZE, cursor = cursor)
            if (!response.isSuccessful) {
                if (response.code() == 404) session.storeCursor("reels", null)
                return@withContext false
            }
            val dtos = response.body() ?: return@withContext false
            val (nextCursor, more) = parseCursorHeaders(response.headers())
            if (dtos.isEmpty()) {
                session.storeCursor("reels", null)
                return@withContext false
            }
            upsertReelPage(dtos)
            if (!more || nextCursor.isNullOrBlank()) {
                session.storeCursor("reels", null)
                return@withContext false
            }
            session.storeCursor("reels", nextCursor)
            true
        } catch (e: java.io.IOException) { false }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
        } finally {
            loadMoreInFlight.set(false)
        }
    }
    private suspend fun upsertReelPage(serverReels: List<com.example.data.ai.dto.ReelSyncDto>) {
        if (serverReels.isEmpty()) return
        val db = com.example.data.database.ShopDatabase.getDatabase(context)
        db.withTransaction {
            val existingById = shopDao.getReelsByIds(serverReels.map { it.id }).associateBy { it.id }
            for (dto in serverReels) {
                val ex = existingById[dto.id]
                if (ex == null) {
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
                            isVisible = dto.isVisible ?: true,
                            dateAdded = if (dto.dateAdded != 0L) dto.dateAdded else System.currentTimeMillis()
                        ).resolved()
                    )
                } else {
                    shopDao.insertReel(ex.copy(
                        productId = dto.productId.takeIf { it.isNotBlank() } ?: ex.productId,
                        merchantId = dto.merchantId.takeIf { it.isNotBlank() } ?: ex.merchantId,
                        merchantName = dto.merchantName.takeIf { it.isNotBlank() } ?: ex.merchantName,
                        merchantAvatar = dto.merchantAvatar.takeIf { it.isNotBlank() } ?: ex.merchantAvatar,
                        videoUri = dto.videoUri, thumbnailUri = dto.thumbnailUri, audioUri = dto.audioUri,
                        description = dto.description,
                        viewsCount = maxOf(ex.viewsCount, dto.viewsCount),
                        likesCount = dto.likesCount,
                        isVisible = dto.isVisible ?: ex.isVisible
                    ).resolved())
                }
                android.util.Log.i("ReelStore", "upsertReelPage processed=${serverReels.size}")
            }
        }
    }
}
