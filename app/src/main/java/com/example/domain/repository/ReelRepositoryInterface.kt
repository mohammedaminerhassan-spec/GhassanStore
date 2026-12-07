package com.example.domain.repository
import com.example.core.domain.Result
import com.example.data.database.ReelEntity
import kotlinx.coroutines.flow.Flow
interface ReelRepositoryInterface {
    fun getAllReels(): Flow<List<ReelEntity>>
    fun getRecentVisibleReels(limit: Int): Flow<List<ReelEntity>>
    fun getReelsByMerchant(merchantId: String): Flow<List<ReelEntity>>
    fun getRecentReelsByMerchant(merchantId: String, limit: Int): Flow<List<ReelEntity>>
    fun getRecentOwnerReelsByMerchant(merchantId: String, limit: Int): Flow<List<ReelEntity>>
    suspend fun addReel(productId: String, videoUri: String, description: String): Result<Unit>
    suspend fun addReelDirectly(productId: String, videoUri: String, description: String): Result<Unit>
    suspend fun toggleLike(reelId: String, productId: String?)
    fun isLiked(reelId: String): Boolean
    fun getLikedReelIds(): Flow<Set<String>>
    fun getReelReactions(): Flow<Map<String, String>>
    suspend fun setReaction(reelId: String, reaction: String?)
    fun getReaction(reelId: String): String?
    suspend fun softDeleteReel(reelId: String): Boolean
    suspend fun updateReelDescription(reelId: String, newDescription: String): Boolean
    suspend fun retryReelUpload(reelId: String)
}
