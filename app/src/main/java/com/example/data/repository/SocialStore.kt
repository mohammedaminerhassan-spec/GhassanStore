package com.example.data.repository
import com.example.core.util.MediaUtils
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ShopDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
class SocialStore(
    private val shopDao: ShopDao,
    private val aiApiService: AiApiService,
    private val appScope: CoroutineScope,
    private val session: SessionState,
    private val media: MediaStore,
    private val engagement: EngagementRepository
) {
    private data class LikeOp(
        val reelId: String,
        val desiredLiked: Boolean,
        val wasLiked: Boolean,
        val prevCount: Int?,
        val epochUserId: String?
    )
    private data class FollowOp(
        val myId: String,
        val targetId: String,
        val follow: Boolean
    )
    private val likeOps = Channel<LikeOp>(Channel.UNLIMITED)
    private val followOps = Channel<FollowOp>(Channel.UNLIMITED)
    private val commentRetryInFlight: MutableSet<String> =
        java.util.Collections.synchronizedSet(mutableSetOf())

    init {
        appScope.launch(Dispatchers.IO) {
            for (op in likeOps) {
                try { processLikeOp(op) } catch (_: Exception) {}
            }
        }
        appScope.launch(Dispatchers.IO) {
            for (op in followOps) {
                try { processFollowOp(op) } catch (_: Exception) {}
            }
        }
    }

    private suspend fun processLikeOp(op: LikeOp) {
        if (op.epochUserId.isNullOrBlank()) return
        if (session.currentUserValue()?.id != op.epochUserId) return
        val resp = try {
            aiApiService.likeReel(op.reelId, com.example.data.ai.dto.ReelLikeRequestDto(liked = op.desiredLiked))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { null }
        if (session.currentUserValue()?.id != op.epochUserId) return
        val serverCount = resp?.body()?.likesCount
        if (resp?.isSuccessful == true && serverCount != null) {
            shopDao.updateReelLikes(op.reelId, serverCount)
        } else {
            val stillOptimistic = engagement.likedReelIds.value.contains(op.reelId) == op.desiredLiked
            if (stillOptimistic) {
                engagement.setLikedReel(op.reelId, op.wasLiked)
                if (op.prevCount != null) shopDao.updateReelLikes(op.reelId, op.prevCount)
            }
        }
    }

    private suspend fun processFollowOp(op: FollowOp) {
        if (session.currentUserValue()?.id != op.myId) return
        val wasFollowing = try {
            shopDao.getFollowingIds(op.myId).first().contains(op.targetId)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { !op.follow }
        if (op.follow) {
            shopDao.insertFollower(
                com.example.data.database.FollowerEntity(
                    id = "${op.myId}_${op.targetId}",
                    followerId = op.myId,
                    followingId = op.targetId
                )
            )
        } else {
            shopDao.removeFollower(op.myId, op.targetId)
        }
        val ok = try {
            if (op.follow) {
                aiApiService.followUser(
                    com.example.data.ai.dto.FollowRequestDto(followingId = op.targetId, userId = op.myId)
                ).isSuccessful
            } else {
                aiApiService.unfollowUser(op.targetId).isSuccessful
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { false }
        if (!ok) {
            if (session.currentUserValue()?.id != op.myId) return
            try {
                val nowFollowing = shopDao.getFollowingIds(op.myId).first().contains(op.targetId)
                if (nowFollowing == op.follow) {
                    if (wasFollowing) {
                        shopDao.insertFollower(
                            com.example.data.database.FollowerEntity(
                                id = "${op.myId}_${op.targetId}",
                                followerId = op.myId,
                                followingId = op.targetId
                            )
                        )
                    } else {
                        shopDao.removeFollower(op.myId, op.targetId)
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun getCommentsForReel(reelId: String): Flow<List<com.example.data.database.CommentEntity>> {
        return shopDao.getCommentsForReel(reelId)
    }
    suspend fun syncCommentsFromServer(reelId: String) {
        try {
            val resp = aiApiService.getReelComments(reelId)
            if (!resp.isSuccessful) return
            val body = resp.body() ?: return
            val serverIds = HashSet<String>(body.comments.size)
            for (dto in body.comments) {
                if (dto.id.isNotBlank()) serverIds.add(dto.id)
                val existing = shopDao.getCommentById(dto.id)
                if (existing == null) {
                    shopDao.insertComment(
                        com.example.data.database.CommentEntity(
                            id = dto.id,
                            reelId = dto.reelId,
                            merchantId = dto.merchantId,
                            merchantName = dto.merchantName,
                            merchantAvatar = MediaUtils.resolveMediaUrl(dto.merchantAvatar),
                            commentText = dto.text,
                            imageUrl = MediaUtils.resolveMediaUrl(dto.imageUrl),
                            timestamp = if (dto.timestamp != 0L) dto.timestamp else System.currentTimeMillis()
                        )
                    )
                } else {
                    shopDao.insertComment(existing.copy(
                        merchantName = dto.merchantName.takeIf { it.isNotBlank() } ?: existing.merchantName,
                        merchantAvatar = MediaUtils.resolveMediaUrl(dto.merchantAvatar.takeIf { it.isNotBlank() } ?: existing.merchantAvatar),
                        commentText = dto.text.takeIf { it.isNotBlank() } ?: existing.commentText,
                        imageUrl = MediaUtils.resolveMediaUrl(dto.imageUrl.takeIf { it.isNotBlank() } ?: existing.imageUrl),
                        timestamp = if (dto.timestamp != 0L) dto.timestamp else existing.timestamp
                    ))
                }
            }
            val myIdNow = session.currentUserValue()?.id
            if (myIdNow != null) {
                val localRows = try { shopDao.getCommentsForReel(reelId).first() } catch (_: Exception) { emptyList() }
                if (body.comments.isEmpty()) {
                    for (stale in localRows) {
                        if (stale.merchantId == myIdNow) continue
                        try { shopDao.deleteCommentById(stale.id) } catch (_: Exception) {}
                    }
                } else if (body.comments.all { it.timestamp > 0L }) {
                    val oldestServerTs = body.comments.minOfOrNull { it.timestamp } ?: 0L
                    for (stale in localRows) {
                        if (stale.id in serverIds) continue
                        if (stale.merchantId == myIdNow) continue
                        if (stale.timestamp < oldestServerTs) continue
                        try { shopDao.deleteCommentById(stale.id) } catch (_: Exception) {}
                    }
                }
            }
            retryPendingComments(reelId, serverIds)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {}
    }
    private fun scheduleCommentRetry(reelId: String) {
        if (!commentRetryInFlight.add(reelId)) return
        appScope.launch(Dispatchers.IO) {
            try {
                kotlinx.coroutines.delay(30_000L)
                syncCommentsFromServer(reelId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {} finally {
                commentRetryInFlight.remove(reelId)
            }
        }
    }
    private suspend fun retryPendingComments(reelId: String, serverIds: Set<String>) {
        val myId = session.currentUserValue()?.id ?: return
        val local = try {
            shopDao.getCommentsForReel(reelId).first()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        val now = System.currentTimeMillis()
        for (pending in local) {
            if (pending.id in serverIds) continue
            if (pending.merchantId != myId) continue
            if (now - pending.timestamp > 24L * 60L * 60L * 1000L) continue
            try {
                var imageUrl = pending.imageUrl
                if (imageUrl.isNotBlank() && !isRemoteOrServerPath(imageUrl)) {
                    val uploaded = media.uploadToCdn(imageUrl, kind = "comment")
                    if (!isRemoteOrServerPath(uploaded)) continue
                    imageUrl = uploaded
                    try { shopDao.insertComment(pending.copy(imageUrl = uploaded)) } catch (_: Exception) {}
                }
                val resp = aiApiService.addReelComment(
                    reelId,
                    com.example.data.ai.dto.ReelCommentRequestDto(id = pending.id, text = pending.commentText, image_url = imageUrl)
                )
                if (resp.isSuccessful) {
                    val body = resp.body()
                    if (body != null && body.id.isNotBlank() && body.id != pending.id) {
                        try { shopDao.deleteCommentById(pending.id) } catch (_: Exception) {}
                        try {
                            shopDao.insertComment(
                                com.example.data.database.CommentEntity(
                                    id = body.id,
                                    reelId = body.reelId.ifBlank { reelId },
                                    merchantId = body.merchantId.ifBlank { pending.merchantId },
                                    merchantName = body.merchantName.ifBlank { pending.merchantName },
                                    merchantAvatar = MediaUtils.resolveMediaUrl(body.merchantAvatar.ifBlank { pending.merchantAvatar }),
                                    commentText = body.text.ifBlank { pending.commentText },
                                    imageUrl = MediaUtils.resolveMediaUrl(body.imageUrl.ifBlank { imageUrl }),
                                    timestamp = if (body.timestamp != 0L) body.timestamp else pending.timestamp
                                )
                            )
                        } catch (_: Exception) {
                            try { shopDao.insertComment(pending) } catch (_: Exception) {}
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }
    private fun isRemoteOrServerPath(u: String): Boolean =
        u.startsWith("http://") || u.startsWith("https://") ||
            u.startsWith("/uploads/") || u.startsWith("/api/v1/media/")
    suspend fun flushAllPendingComments(ownerId: String): Int {
        if (ownerId.isBlank()) return 0
        val since = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        val reelIds = try { shopDao.getOwnCommentReelIds(ownerId, since, limit = 50) }
            catch (_: Exception) { emptyList() }
        var synced = 0
        for (reelId in reelIds) {
            try {
                syncCommentsFromServer(reelId)
                synced++
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
        return synced
    }
    suspend fun flushPendingDeletes(ownerId: String): Int {
        if (ownerId.isBlank()) return 0
        val pending = try { shopDao.getPendingDeletesForMerchant(ownerId, limit = 100) }
            catch (_: Exception) { emptyList() }
        var deleted = 0
        for (item in pending) {
            val resp = try {
                aiApiService.deleteReelComment(item.reelId, item.commentId)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
              catch (_: Exception) { null }
            if (resp?.isSuccessful == true || resp?.code() == 404) {
                try { shopDao.deleteCommentById(item.commentId) } catch (_: Exception) {}
                try { shopDao.deletePendingDelete(item.id) } catch (_: Exception) {}
                deleted++
            }
        }
        return deleted
    }

    suspend fun addComment(reelId: String, commentText: String, imageUri: android.net.Uri? = null): com.example.data.database.CommentEntity {
        val user = session.currentUserValue()
        val commentId = java.util.UUID.randomUUID().toString()
        var uploadedImageUrl = ""
        var imageUploadFailed = false
        if (user != null && imageUri != null) {
            try {
                val raw = media.uploadToCdn(imageUri.toString(), kind = "comment")
                uploadedImageUrl = if (isRemoteOrServerPath(raw)) raw else ""
                if (uploadedImageUrl.isBlank()) {
                    imageUploadFailed = true
                    android.util.Log.w("ShopRepo", "comment image upload failed (not a server URL) reel=$reelId")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ShopRepo", "comment image upload exception reel=$reelId", e)
                imageUploadFailed = true
                uploadedImageUrl = ""
            }
        }
        val comment = com.example.data.database.CommentEntity(
            id = commentId,
            reelId = reelId,
            merchantId = user?.id ?: "guest_user",
            merchantName = user?.name ?: "زائر مغربي",
            merchantAvatar = user?.avatarUri ?: "",
            commentText = commentText,
            imageUrl = if (imageUploadFailed) imageUri?.toString().orEmpty() else uploadedImageUrl
        )
        shopDao.insertComment(comment)
        if (user == null) {
            // Anonymous (session cleared mid-compose): keep the comment
            // local-only. Posting it would attribute it server-side to a
            // spoofable "guest_user" identity. (The auth gate normally
            // prevents ever reaching here signed-out.)
            return comment
        }
        if (imageUploadFailed) {
            scheduleCommentRetry(reelId)
            return comment
        }
        appScope.launch(Dispatchers.IO) {
            try {
                val resp = aiApiService.addReelComment(
                    reelId,
                    com.example.data.ai.dto.ReelCommentRequestDto(id = commentId, text = commentText, image_url = uploadedImageUrl)
                )
                if (resp.isSuccessful) {
                    val body = resp.body()
                    if (body != null && body.id.isNotBlank()) {
                        try { shopDao.deleteCommentById(commentId) } catch (_: Exception) {}
                        try {
                            shopDao.insertComment(
                                com.example.data.database.CommentEntity(
                                    id = body.id,
                                    reelId = body.reelId.ifBlank { reelId },
                                    merchantId = body.merchantId.ifBlank { user?.id ?: "guest_user" },
                                    merchantName = body.merchantName.ifBlank { user?.name ?: "زائر مغربي" },
                                    merchantAvatar = MediaUtils.resolveMediaUrl(body.merchantAvatar.ifBlank { user?.avatarUri ?: "" }),
                                    commentText = body.text.ifBlank { commentText },
                                    imageUrl = MediaUtils.resolveMediaUrl(body.imageUrl.ifBlank { uploadedImageUrl }),
                                    timestamp = if (body.timestamp != 0L) body.timestamp else System.currentTimeMillis()
                                )
                            )
                        } catch (_: Exception) {
                            try { shopDao.insertComment(comment) } catch (_: Exception) {}
                        }
                    } else {
                        android.util.Log.w("ShopRepo", "addReelComment parse failed (empty id) reel=$reelId")
                        scheduleCommentRetry(reelId)
                    }
                } else {
                    android.util.Log.w("ShopRepo", "addReelComment HTTP ${resp.code()} reel=$reelId")
                    scheduleCommentRetry(reelId)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ShopRepo", "addReelComment exception reel=$reelId", e)
                scheduleCommentRetry(reelId)
            }
        }
        return comment
    }
    suspend fun deleteComment(commentId: String): Boolean {
        val existing = try { shopDao.getCommentById(commentId) } catch (_: Exception) { null }
        val reelId = existing?.reelId.orEmpty()
        if (reelId.isBlank()) {
            if (existing != null) shopDao.deleteCommentById(commentId)
            return true
        }
        val resp = try {
            aiApiService.deleteReelComment(reelId, commentId)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { null }
        if (resp?.isSuccessful == true || resp?.code() == 404) {
            shopDao.deleteCommentById(commentId)
            try { shopDao.deletePendingDelete("$reelId/$commentId") } catch (_: Exception) {}
            return true
        }
        try {
            shopDao.insertPendingDelete(
                com.example.data.database.PendingDeleteEntity(
                    id = "$reelId/$commentId",
                    reelId = reelId,
                    commentId = commentId,
                    merchantId = existing?.merchantId ?: session.currentUserValue()?.id.orEmpty()
                )
            )
        } catch (_: Exception) {}
        return false
    }
    suspend fun toggleReelLike(reelId: String, productId: String?, isLikedNow: Boolean? = null) {
        val epoch = session.currentUserValue()?.id
        val wasLiked = engagement.likedReelIds.value.contains(reelId)
        val prevCount = shopDao.getReelById(reelId)?.likesCount
        val liked: Boolean = if (isLikedNow != null) {
            engagement.setLikedReel(reelId, isLikedNow)
            isLikedNow
        } else {
            engagement.toggleLikedReel(reelId)
        }
        val reel = shopDao.getReelById(reelId)
        if (reel != null) {
            val newCount = if (liked) reel.likesCount + 1 else (reel.likesCount - 1).coerceAtLeast(0)
            shopDao.updateReelLikes(reelId, newCount)
        }
        likeOps.trySend(LikeOp(reelId, liked, wasLiked, prevCount, epoch))
    }
    fun isReelLiked(reelId: String): Boolean = engagement.likedReelIds.value.contains(reelId)
    fun getLikedReelIds(): Flow<Set<String>> = engagement.likedReelIds
    fun getReelReactions(): Flow<Map<String, String>> = engagement.reelReactions
    suspend fun setReelReaction(reelId: String, reaction: String?) {
        engagement.setReaction(reelId, reaction)
    }
    fun getReelReaction(reelId: String): String? = engagement.reelReactions.value[reelId]
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun getFollowingIds(): kotlinx.coroutines.flow.Flow<Set<String>> {
        return session.currentUser.flatMapLatest { user ->
            if (user == null) kotlinx.coroutines.flow.flowOf(emptySet())
            else shopDao.getFollowingIds(user.id).map { it.toSet() }
        }
    }
    suspend fun persistFollow(targetId: String, follow: Boolean) {
        val myId = session.currentUserValue()?.id ?: return
        followOps.trySend(FollowOp(myId, targetId, follow))
    }
}
