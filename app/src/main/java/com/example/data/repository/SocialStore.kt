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
    private val media: MediaStore,
    // H5: single persisted likes/reactions truth (was duplicated in SessionState).
    private val engagement: EngagementRepository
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
                }
            }
            // H3(b): reconcile server-side deletions for OTHER users'
            // comments. Own comments absent from the page are pending
            // outbox entries (retryPendingComments below) and are kept.
            // Note: only this page (30) is authoritative — a comment older
            // than the page window could be wrongly deleted if it falls
            // off page 1 while still on the server. Guard: only delete
            // rows NEWER than the oldest server comment on this page.
            val myIdNow = session.currentUserValue()?.id
            if (myIdNow != null && body.comments.isNotEmpty()) {
                val oldestServerTs = body.comments.minOfOrNull { it.timestamp } ?: 0L
                val localRows = try { shopDao.getCommentsForReel(reelId).first() } catch (_: Exception) { emptyList() }
                for (stale in localRows) {
                    if (stale.id in serverIds) continue
                    if (stale.merchantId == myIdNow) continue
                    if (oldestServerTs > 0L && stale.timestamp < oldestServerTs) continue
                    try { shopDao.deleteCommentById(stale.id) } catch (_: Exception) {}
                }
            }
            retryPendingComments(reelId, serverIds)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {}
    }
    private fun scheduleCommentRetry(reelId: String) {
        appScope.launch(Dispatchers.IO) {
            try {
                kotlinx.coroutines.delay(30_000L)
                syncCommentsFromServer(reelId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
    }
    // Local rows the server does not have yet are pending outbox entries
    // (their client idempotency id makes the resend safe). Only the current
    // user's recent comments qualify, so a moderator-deleted old comment is
    // never resurrected by a later sync.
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
            // M10: 24h window (was 7d). A comment a moderator deleted
            // server-side is indistinguishable from a never-acked pending
            // comment; the wider the retry window, the longer a moderated
            // comment can be resurrected by this loop. 24h bounds that
            // while still covering realistic offline periods.
            if (now - pending.timestamp > 24L * 60L * 60L * 1000L) continue
            try {
                val resp = aiApiService.addReelComment(
                    reelId,
                    com.example.data.ai.dto.ReelCommentRequestDto(
                        id = pending.id,
                        text = pending.commentText,
                        image_url = pending.imageUrl
                    )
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
                                    imageUrl = MediaUtils.resolveMediaUrl(body.imageUrl.ifBlank { pending.imageUrl }),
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
                // Keep the pending row for the next sync.
            }
        }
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
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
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
                        // Keep the local row as a pending outbox entry: the
                        // request may have committed server-side, and the
                        // client id lets the retry dedupe instead of losing
                        // the comment (the old delete-on-failure dropped it).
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
        if (resp?.isSuccessful == true || resp?.code() == 404) {
            // 404: already gone server-side (or never reached it) — deleting
            // locally must not wait forever behind the outbox retry.
            shopDao.deleteCommentById(commentId)
        }
    }
    suspend fun toggleReelLike(reelId: String, productId: String?, isLikedNow: Boolean? = null) {
        // Snapshot pre-toggle state so a failed server call can roll the
        // optimistic update back instead of diverging forever (offline/401).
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
        appScope.launch(Dispatchers.IO) {
            val rollback: suspend () -> Unit = {
                engagement.setLikedReel(reelId, wasLiked)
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
