package com.example.data.repository
import com.example.core.util.MediaUtils
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ShopDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
class SocialStore(
    private val shopDao: ShopDao,
    private val aiApiService: AiApiService,
    private val appScope: CoroutineScope,
    private val session: SessionState,
    private val media: MediaStore
) {
    private val likeMutex = Mutex()
    fun getCommentsForReel(reelId: String): Flow<List<com.example.data.database.CommentEntity>> {
        return shopDao.getCommentsForReel(reelId)
    }
    suspend fun syncCommentsFromServer(reelId: String) {
        try {
            val resp = aiApiService.getReelComments(reelId)
            if (!resp.isSuccessful) return
            val body = resp.body() ?: return
            for (dto in body.comments) {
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
                }
            }
        } catch (_: Exception) {}
    }
    suspend fun addComment(reelId: String, commentText: String, imageUri: android.net.Uri? = null): com.example.data.database.CommentEntity {
        val user = session.currentUserValue()
        val commentId = java.util.UUID.randomUUID().toString()
        var uploadedImageUrl = ""
        if (imageUri != null) {
            try {
                val raw = media.uploadToCdn(imageUri.toString(), kind = "comment")
                uploadedImageUrl = if (raw.startsWith("http://") || raw.startsWith("https://") ||
                    raw.startsWith("/uploads/") || raw.startsWith("/api/v1/media/")) raw else ""
                if (uploadedImageUrl.isBlank()) {
                    android.util.Log.w("ShopRepo", "comment image upload failed (not a server URL) reel=$reelId")
                }
            } catch (e: Exception) {
                android.util.Log.w("ShopRepo", "comment image upload exception reel=$reelId", e)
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
            imageUrl = uploadedImageUrl
        )
        shopDao.insertComment(comment)
        appScope.launch(Dispatchers.IO) {
            try {
                val resp = aiApiService.addReelComment(
                    reelId,
                    com.example.data.ai.dto.ReelCommentRequestDto(text = commentText, image_url = uploadedImageUrl)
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
                        // Never leave the optimistic row looking like a sent comment.
                        try { shopDao.deleteCommentById(commentId) } catch (_: Exception) {}
                    }
                } else {
                    android.util.Log.w("ShopRepo", "addReelComment HTTP ${resp.code()} reel=$reelId")
                    try { shopDao.deleteCommentById(commentId) } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                android.util.Log.w("ShopRepo", "addReelComment exception reel=$reelId", e)
                try { shopDao.deleteCommentById(commentId) } catch (_: Exception) {}
            }
        }
        return comment
    }
    suspend fun deleteComment(commentId: String) {
        val reelId = try { shopDao.getCommentById(commentId)?.reelId.orEmpty() } catch (_: Exception) { "" }
        if (reelId.isBlank()) {
            shopDao.deleteCommentById(commentId)
            return
        }
        // Delete locally ONLY after the server confirms: the old code deleted
        // unconditionally, so a failed request silently resurrected the
        // comment on the next sync while the UI claimed it was gone.
        val resp = try {
            aiApiService.deleteReelComment(reelId, commentId)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { null }
        if (resp?.isSuccessful == true) {
            shopDao.deleteCommentById(commentId)
        }
    }
    suspend fun toggleReelLike(reelId: String, productId: String?, isLikedNow: Boolean? = null) {
        // Snapshot pre-toggle state so a failed server call can roll the
        // optimistic update back instead of diverging forever (offline/401).
        val wasLiked = session.isReelLiked(reelId)
        val prevCount = shopDao.getReelById(reelId)?.likesCount
        val liked: Boolean = session.applyLikeLocal(reelId, isLikedNow)
        val reel = shopDao.getReelById(reelId)
        if (reel != null) {
            val newCount = if (liked) reel.likesCount + 1 else (reel.likesCount - 1).coerceAtLeast(0)
            shopDao.updateReelLikes(reelId, newCount)
        }
        appScope.launch(Dispatchers.IO) {
            val rollback: suspend () -> Unit = {
                session.applyLikeLocal(reelId, wasLiked)
                if (prevCount != null) shopDao.updateReelLikes(reelId, prevCount)
            }
            try {
                likeMutex.withLock {
                    val resp = aiApiService.likeReel(
                        reelId,
                        com.example.data.ai.dto.ReelLikeRequestDto(liked = liked)
                    )
                    val serverCount = resp.body()?.likesCount
                    if (resp.isSuccessful && serverCount != null) {
                        shopDao.updateReelLikes(reelId, serverCount)
                    } else {
                        rollback()
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                rollback()
            }
        }
    }
    fun isReelLiked(reelId: String): Boolean = session.isReelLiked(reelId)
    fun getLikedReelIds(): Flow<Set<String>> = session.likedReelIds()
    fun getReelReactions(): Flow<Map<String, String>> = session.reelReactions()
    suspend fun setReelReaction(reelId: String, reaction: String?) {
        session.setReelReaction(reelId, reaction)
    }
    fun getReelReaction(reelId: String): String? = session.getReelReaction(reelId)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun getFollowingIds(): kotlinx.coroutines.flow.Flow<Set<String>> {
        return session.currentUser.flatMapLatest { user ->
            if (user == null) kotlinx.coroutines.flow.flowOf(emptySet())
            else shopDao.getFollowingIds(user.id).map { it.toSet() }
        }
    }
    suspend fun persistFollow(targetId: String, follow: Boolean) {
        val myId = session.currentUserValue()?.id ?: return
        // Pre-toggle snapshot for rollback (the Room row is the source the
        // following-ids collector reads, so rolling it back fixes the UI too).
        val wasFollowing = try {
            shopDao.getFollowingIds(myId).first().contains(targetId)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { !follow }
        if (follow) {
            shopDao.insertFollower(
                com.example.data.database.FollowerEntity(
                    id = "${myId}_${targetId}",
                    followerId = myId,
                    followingId = targetId
                )
            )
        } else {
            shopDao.removeFollower(myId, targetId)
        }
        appScope.launch(Dispatchers.IO) {
            val ok = try {
                if (follow) {
                    aiApiService.followUser(
                        com.example.data.ai.dto.FollowRequestDto(
                            followingId = targetId,
                            userId = myId
                        )
                    ).isSuccessful
                } else {
                    aiApiService.unfollowUser(targetId).isSuccessful
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
              catch (_: Exception) { false }
            if (!ok) {
                try {
                    if (wasFollowing) {
                        shopDao.insertFollower(
                            com.example.data.database.FollowerEntity(
                                id = "${myId}_$targetId",
                                followerId = myId,
                                followingId = targetId
                            )
                        )
                    } else {
                        shopDao.removeFollower(myId, targetId)
                    }
                } catch (_: Exception) {}
            }
        }
    }
}
