package com.example.data.database
import androidx.room.*
import androidx.paging.PagingSource
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.BuildConfig
import com.example.core.util.MediaUtils
import kotlinx.coroutines.flow.Flow
@Entity(
    tableName = "products",
    indices = [
        Index("merchantId"),
        Index("category"),
        Index("dateAdded"),
        Index(value = ["merchantId", "dateAdded"]),
        Index(value = ["dateAdded", "id"]),
        Index(value = ["category", "dateAdded", "id"]),
        Index(value = ["isVisible", "moderationStatus", "dateAdded", "id"])
    ]
)
data class ProductEntity(
    @PrimaryKey val id: String,
    val title: String,
    val description: String,
    val category: String,
    val quantity: Int,
    val price: Double,
    val currency: String,
    val logoUri: String,
    val imagesUris: String = "",
    val reelsUri: String,
    val merchantId: String,
    val merchantName: String,
    val merchantPhone: String,
    val likes: Int = 0,
    // 0 = unrated (matches domain Product; never fabricate 4.8 for new rows).
    val rating: Float = 0f,
    val dateAdded: Long = System.currentTimeMillis(),
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val address: String = "",
    val commercialZone: String = "",
    val facebookLink: String = "",
    val instagramLink: String = "",
    val whatsappNumber: String = "",
    val barcodeValue: String = "",
    val barcodeImageUri: String = "",
    val barcodeType: String = "",
    @ColumnInfo(defaultValue = "0") val isVisible: Boolean = false,
    @ColumnInfo(defaultValue = "'unknown'") val moderationStatus: String = "unknown",
    // Offline-outbox poison control (v24): failed flush attempts + next due time.
    @ColumnInfo(defaultValue = "0") val attemptCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val nextRetryAt: Long = 0L
) {
    fun resolved() = copy(
        logoUri = MediaUtils.resolveMediaUrl(logoUri),
        imagesUris = MediaUtils.resolveMediaUrls(imagesUris),
        reelsUri = MediaUtils.resolveMediaUrl(reelsUri),
        barcodeImageUri = MediaUtils.resolveMediaUrl(barcodeImageUri)
    )
}
@Entity(
    tableName = "reels",
    indices = [
        Index("merchantId"),
        Index(value = ["isDeleted", "isVisible", "dateAdded", "id"]),
        Index("productId")
    ]
)
data class ReelEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val videoUri: String,
    val thumbnailUri: String = "",
    val audioUri: String = "",
    val description: String,
    val viewsCount: Int = 0,
    val likesCount: Int = 0,
    val merchantId: String,
    val merchantName: String,
    val merchantAvatar: String,
    val isDeleted: Boolean = false,
    val isVisible: Boolean = true,
    val dateAdded: Long = System.currentTimeMillis()
) {
    fun resolved() = copy(
        videoUri = MediaUtils.resolveMediaUrl(videoUri),
        thumbnailUri = MediaUtils.resolveMediaUrl(thumbnailUri),
        audioUri = MediaUtils.resolveMediaUrl(audioUri),
        merchantAvatar = MediaUtils.resolveMediaUrl(merchantAvatar)
    )
}
@Entity(
    tableName = "reel_outbox",
    indices = [
        Index("status"), Index("merchantId"),
        Index(value = ["merchantId", "status", "createdAt"])
    ]
)
data class ReelOutboxEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val localVideoUri: String,
    val description: String,
    val merchantId: String,
    val merchantName: String,
    val merchantAvatar: String,
    val status: String = "PENDING",
    val failureReason: String = "",
    val retryCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    // Direct-upload resume (v24): presigned object persisted BEFORE the PUT,
    // so a retry can complete the same object instead of re-uploading bytes.
    val presignObjectKey: String = "",
    val presignSizeBytes: Long = 0L
)
@Entity(tableName = "merchants")
data class MerchantEntity(
    @PrimaryKey val id: String,
    val name: String,
    val phone: String,
    val email: String,
    val avatarUri: String,
    val coverUri: String,
    val followersCount: Int = 0,
    val productsCount: Int = 0,
    val reelsCount: Int = 0,
    val isGoogleAccount: Boolean = false,
    val isBanned: Boolean = false,
    val isVerified: Boolean = false,
    val hasSubscription: Boolean = false,
    val accountType: String = "personal",
    val storeDescription: String = "",
    val storeAddress: String = "",
    val storeResponseTime: String = "",
    val storePaymentInfo: String = ""
) {
    val isProfessional: Boolean get() = accountType.equals("professional", ignoreCase = true)
    fun resolved() = copy(
        avatarUri = MediaUtils.resolveMediaUrl(avatarUri),
        coverUri = MediaUtils.resolveMediaUrl(coverUri)
    )
}
@Entity(tableName = "local_credentials")
data class LocalCredentialEntity(
    @PrimaryKey val userId: String,
    val passwordHash: String,
    val updatedAt: Long = System.currentTimeMillis()
)
@Entity(tableName = "chat_history")
data class ChatHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val sender: String,
    val message: String,
    val timestamp: Long = System.currentTimeMillis()
)
@Entity(
    tableName = "comments",
    indices = [Index("reelId")]
)
data class CommentEntity(
    @PrimaryKey val id: String,
    val reelId: String,
    val merchantId: String,
    val merchantName: String,
    val merchantAvatar: String,
    val commentText: String,
    val imageUrl: String = "",
    val timestamp: Long = System.currentTimeMillis()
)
@Entity(
    tableName = "messages",
    indices = [
        Index("conversationId"),
        // Unique (v24): writers must store a non-empty unique key per row
        // (server rows use their own id; migration backfills legacy '' rows).
        Index(value = ["idempotencyKey"], unique = true),
        Index(value = ["conversationId", "conversationSeq"]),
        Index(value = ["conversationId", "status", "timestamp"])
    ]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val senderId: String,
    val messageText: String = "",
    val messageType: String = "text",
    val mediaUrl: String = "",
    val isRead: Boolean = false,
    val timestamp: Long = System.currentTimeMillis(),
    val idempotencyKey: String = "",
    val status: String = "SENT",
    val conversationSeq: Long = 0L,
    val durationSeconds: Int = 0,
    val fileName: String = "",
    val fileSize: Long = 0L,
    val mimeType: String = "",
    val thumbnailUrl: String = "",
    val productJson: String = "",
    // Chat outbox poison control (v24): attempts + next due time; status FAILED is terminal.
    @ColumnInfo(defaultValue = "0") val attemptCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val nextRetryAt: Long = 0L
)
@Entity(
    tableName = "conversations",
    indices = [Index(value = ["user1Id", "user2Id"])]
)
data class ConversationEntity(
    @PrimaryKey val id: String,
    val user1Id: String,
    val user2Id: String,
    val otherUserName: String = "",
    val otherUserAvatar: String = "",
    val lastMessage: String = "",
    val lastMessageAt: Long = System.currentTimeMillis(),
    val unreadCount: Int = 0,
    val isOnline: Boolean = false,
    val lastSeq: Long = 0L,
    // True once the server confirmed there is no older history (v24).
    @ColumnInfo(defaultValue = "0") val historyExhausted: Boolean = false
)
@Entity(
    tableName = "followers",
    indices = [Index("followerId"), Index("followingId")]
)
data class FollowerEntity(
    @PrimaryKey val id: String,
    val followerId: String,
    val followingId: String,
    val createdAt: Long = System.currentTimeMillis()
)
@Entity(tableName = "local_notifications")
data class NotificationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val body: String,
    val type: String = "INFO",
    val isRead: Boolean = false,
    val metadataJson: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    // Owning account (v24) so persisted pushes never bleed across accounts.
    @ColumnInfo(defaultValue = "''") val ownerId: String = ""
)
@Entity(
    tableName = "pending_deletes",
    indices = [Index("merchantId")]
)
data class PendingDeleteEntity(
    @PrimaryKey val id: String,
    val reelId: String,
    val commentId: String,
    val merchantId: String,
    val createdAt: Long = System.currentTimeMillis()
)
@Dao
interface ShopDao {
    @Query("DELETE FROM products")
    suspend fun clearProducts()
    @Query("DELETE FROM reels")
    suspend fun clearReels()
    @Query("DELETE FROM merchants")
    suspend fun clearMerchants()
    @Query("DELETE FROM comments")
    suspend fun clearComments()
    @Query("DELETE FROM messages")
    suspend fun clearMessages()
    @Query("DELETE FROM conversations")
    suspend fun clearConversations()
    @Query("DELETE FROM followers")
    suspend fun clearFollowers()
    @Query("DELETE FROM local_notifications")
    suspend fun clearNotifications()
    @androidx.room.Transaction
    suspend fun clearAllData() {
        clearProducts()
        clearReels()
        clearReelOutbox()
        clearMerchants()
        clearChatHistory()
        clearComments()
        clearMessages()
        clearConversations()
        clearFollowers()
        clearNotifications()
        clearCredentials()
    }
    @Query("DELETE FROM local_credentials")
    suspend fun clearCredentials()
    // ---- H4: owner-scoped logout wipe -------------------------------------
    // Deletes every OTHER account's rows while preserving the outgoing
    // owner's unsynced work: local_ pending products (re-uploaded next
    // login by SyncStore) and reel_outbox rows (+ their reel rows).
    // Tables without an owner column (chat_history, local_notifications)
    // are session-scoped caches and are fully deleted by the
    // caller via clearChatHistory()/clearNotifications().
    // Order matters: messages before conversations (subquery), reels
    // before reel_outbox is not required (outbox is preserved, reels
    // preserve via NOT EXISTS against it).
    @Query("DELETE FROM messages WHERE conversationId NOT IN (SELECT id FROM conversations WHERE user1Id = :owner OR user2Id = :owner)")
    suspend fun deleteMessagesNotOfOwner(owner: String)
    @Query("DELETE FROM conversations WHERE user1Id != :owner AND user2Id != :owner")
    suspend fun deleteConversationsNotOfOwner(owner: String)
    @Query("DELETE FROM products WHERE NOT (merchantId = :owner AND substr(id, 1, 6) = 'local_')")
    suspend fun deleteProductsExceptOwnerPending(owner: String)
    @Query("DELETE FROM reels WHERE NOT (merchantId = :owner AND EXISTS (SELECT 1 FROM reel_outbox WHERE reel_outbox.id = reels.id AND reel_outbox.merchantId = :owner))")
    suspend fun deleteReelsExceptOwnerPending(owner: String)
    @Query("DELETE FROM reel_outbox WHERE merchantId != :owner")
    suspend fun deleteReelOutboxNotOfOwner(owner: String)
    @Query("DELETE FROM merchants WHERE id != :owner")
    suspend fun deleteMerchantsNotOfOwner(owner: String)
    @Query("DELETE FROM local_credentials WHERE userId != :owner")
    suspend fun deleteCredentialsNotOfOwner(owner: String)
    @Query("DELETE FROM comments WHERE merchantId != :owner")
    suspend fun deleteCommentsNotOfOwner(owner: String)
    @Query("DELETE FROM followers WHERE followerId != :owner")
    suspend fun deleteFollowersNotOfOwner(owner: String)
    // ---- G-13: preserve EVERY account's unsynced work on logout -----------
    // Pending rows are owner-tagged; the next login of that owner flushes
    // them (SyncStore filters by current owner). Only synced caches of
    // other accounts are deleted.
    @Query("DELETE FROM products WHERE substr(id, 1, 6) <> 'local_'")
    suspend fun deleteSyncedProductsKeepAllPending()
    @Query("DELETE FROM reels WHERE NOT EXISTS (SELECT 1 FROM reel_outbox WHERE reel_outbox.id = reels.id)")
    suspend fun deleteSyncedReelsKeepAllPending()
    @Query("DELETE FROM reel_outbox WHERE status NOT IN ('PENDING','UPLOADING','FAILED')")
    suspend fun deleteFinishedReelOutbox()
    @Query("DELETE FROM conversations WHERE user1Id != :owner AND user2Id != :owner AND id NOT IN (SELECT DISTINCT conversationId FROM messages WHERE status = 'PENDING') AND substr(id,1,6) <> 'local_'")
    suspend fun deleteConversationsKeepPending(owner: String)
    @Query("DELETE FROM messages WHERE status <> 'PENDING' AND conversationId NOT IN (SELECT id FROM conversations)")
    suspend fun deleteOrphanSentMessages()
    @Query("DELETE FROM comments WHERE timestamp < :recentCutoff")
    suspend fun deleteOldComments(recentCutoff: Long)
    @Query("DELETE FROM merchants WHERE id != :owner AND id NOT IN (SELECT DISTINCT merchantId FROM products WHERE substr(id,1,6) = 'local_') AND id NOT IN (SELECT DISTINCT merchantId FROM reel_outbox)")
    suspend fun deleteMerchantsKeepPendingOwners(owner: String)
    @Query("DELETE FROM pending_deletes WHERE merchantId != :owner")
    suspend fun deletePendingDeletesNotOfOwner(owner: String)
    /**
     * One atomic "store an incoming message and its side effects" step.
     * The check-then-insert used to run as separate statements from two
     * collectors (ChatInboxPersister and ChatViewModel) plus the REST sync,
     * so the same message could be inserted and counted unread twice.
     */
    @androidx.room.Transaction
    suspend fun insertIncomingMessageAtomic(
        entity: MessageEntity,
        conversationId: String,
        lastMessage: String,
        timestamp: Long,
        incrementUnread: Boolean
    ): Boolean {
        if (findMessageById(entity.id) != null) return false
        insertMessage(entity)
        updateConversationLastMessageIfNewer(conversationId, lastMessage, timestamp)
        if (incrementUnread) incrementConversationUnread(conversationId)
        return true
    }
    /**
     * Atomic offline-flush remap: delete the local_ row, insert the server
     * row, and re-point its reels/outbox — all in one transaction, so
     * process death mid-flush can no longer leave the product missing
     * until the next feed sync (the old sequence was three separate DAO
     * phases in SyncStore).
     */
    @androidx.room.Transaction
    suspend fun remapLocalProduct(localId: String, updated: ProductEntity) {
        deleteProductById(localId)
        insertProduct(updated)
        val serverId = updated.id
        if (serverId != localId) {
            for (reel in getReelsByProductId(localId, limit = 500)) {
                insertReel(reel.copy(productId = serverId))
            }
            updateReelOutboxProductId(localId, serverId)
            // G-06: reels that FAILED while the product was still local_
            // (404s) become publishable now that the server id exists.
            resetFailedReelOutboxForProduct(serverId)
        }
    }
    @Query("UPDATE reel_outbox SET status = 'PENDING', failureReason = '', retryCount = 0, updatedAt = :now WHERE productId = :productId AND status = 'FAILED'")
    suspend fun resetFailedReelOutboxForProduct(productId: String, now: Long = System.currentTimeMillis())
    @Query("SELECT * FROM reel_outbox WHERE productId = :productId ORDER BY createdAt ASC")
    suspend fun getReelOutboxForProduct(productId: String): List<ReelOutboxEntity>
    /** Transactional delete cascade (G-29): no FKs exist, so do it explicitly. */
    @androidx.room.Transaction
    suspend fun deleteProductCascade(productId: String) {
        deleteCommentsForProduct(productId)
        deleteReelOutboxForProduct(productId)
        deleteReelsForProduct(productId)
        deleteProductById(productId)
    }
    @Query("DELETE FROM comments WHERE reelId IN (SELECT id FROM reels WHERE productId = :productId)")
    suspend fun deleteCommentsForProduct(productId: String)
    @Query("DELETE FROM reel_outbox WHERE productId = :productId")
    suspend fun deleteReelOutboxForProduct(productId: String)
    @Query("DELETE FROM reels WHERE productId = :productId")
    suspend fun deleteReelsForProduct(productId: String)
    @androidx.room.Transaction
    suspend fun deleteReelCascade(reelId: String) {
        deleteCommentByIdForReel(reelId)
        deleteReelOutbox(reelId)
        deleteReelRowById(reelId)
    }
    @Query("DELETE FROM comments WHERE reelId = :reelId")
    suspend fun deleteCommentByIdForReel(reelId: String)
    @Query("DELETE FROM reels WHERE id = :reelId")
    suspend fun deleteReelRowById(reelId: String)
    /**
     * Transactional local_ conversation remap (G-11): moves messages and
     * the conversation row to the server id in one step.
     */
    @androidx.room.Transaction
    suspend fun remapLocalConversation(localId: String, serverId: String) {
        updateMessagesConversationId(localId, serverId)
        deleteConversationRow(localId)
    }
    @Query("UPDATE messages SET conversationId = :newId WHERE conversationId = :oldId")
    suspend fun updateMessagesConversationId(oldId: String, newId: String)
    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteConversationRow(id: String)
    @Query("SELECT * FROM products WHERE isVisible = 1 AND moderationStatus = 'approved' AND substr(id,1,6) <> 'local_' AND id NOT LIKE 'demo-%' AND merchantId NOT LIKE 'demo-%' ORDER BY dateAdded DESC")
    fun getAllProducts(): Flow<List<ProductEntity>>
    @Query("SELECT * FROM products WHERE isVisible = 1 AND moderationStatus = 'approved' AND substr(id,1,6) <> 'local_' AND id NOT LIKE 'demo-%' AND merchantId NOT LIKE 'demo-%' ORDER BY dateAdded DESC, id DESC LIMIT :limit")
    fun getAllProductsLimited(limit: Int): Flow<List<ProductEntity>>
    @Query("SELECT * FROM products WHERE isVisible = 1 AND moderationStatus = 'approved' AND substr(id,1,6) <> 'local_' AND id NOT LIKE 'demo-%' AND merchantId NOT LIKE 'demo-%' ORDER BY dateAdded DESC, id DESC LIMIT :limit")
    fun getRecentProducts(limit: Int): Flow<List<ProductEntity>>
    @Query("SELECT * FROM products WHERE isVisible = 1 AND moderationStatus = 'approved' AND substr(id,1,6) <> 'local_' AND id NOT LIKE 'demo-%' AND merchantId NOT LIKE 'demo-%' ORDER BY dateAdded DESC, id DESC")
    fun getPagedAllProducts(): PagingSource<Int, ProductEntity>
    @Query("SELECT * FROM products WHERE category = :category AND isVisible = 1 AND moderationStatus = 'approved' AND substr(id,1,6) <> 'local_' AND id NOT LIKE 'demo-%' AND merchantId NOT LIKE 'demo-%' ORDER BY dateAdded DESC, id DESC")
    fun getPagedProductsByCategory(category: String): PagingSource<Int, ProductEntity>
    @Query("SELECT * FROM products WHERE isVisible = 1 AND moderationStatus = 'approved' AND substr(id,1,6) <> 'local_' AND id NOT LIKE 'demo-%' AND merchantId NOT LIKE 'demo-%' AND (:category = '' OR category = :category) AND (title LIKE '%' || :query || '%' OR description LIKE '%' || :query || '%') ORDER BY dateAdded DESC, id DESC")
    fun getPagedProductsByQuery(query: String, category: String): PagingSource<Int, ProductEntity>
    @Query("SELECT * FROM products ORDER BY dateAdded DESC LIMIT :limit OFFSET :offset")
    suspend fun getProductsSync(limit: Int, offset: Int): List<ProductEntity>
    @Query("SELECT * FROM products WHERE substr(id, 1, 6) = 'local_' ORDER BY dateAdded ASC, id ASC LIMIT :limit")
    suspend fun getPendingLocalProducts(limit: Int = 100): List<ProductEntity>
    @Query("SELECT * FROM products WHERE substr(id, 1, 6) = 'local_' AND merchantId = :owner ORDER BY dateAdded ASC, id ASC LIMIT :limit")
    suspend fun getPendingLocalProductsForMerchant(owner: String, limit: Int = 100): List<ProductEntity>
    @Query("UPDATE products SET attemptCount = :attempts, nextRetryAt = :nextRetryAt WHERE id = :id")
    suspend fun updateProductRetryState(id: String, attempts: Int, nextRetryAt: Long)
    @Query("UPDATE merchants SET productsCount = productsCount + 1 WHERE id = :id")
    suspend fun incrementMerchantProducts(id: String)
    @Query("UPDATE merchants SET productsCount = CASE WHEN productsCount > 0 THEN productsCount - 1 ELSE 0 END WHERE id = :id")
    suspend fun decrementMerchantProducts(id: String)
    @Query("UPDATE merchants SET reelsCount = reelsCount + 1 WHERE id = :id")
    suspend fun incrementMerchantReels(id: String)
    @Query("UPDATE merchants SET reelsCount = CASE WHEN reelsCount > 0 THEN reelsCount - 1 ELSE 0 END WHERE id = :id")
    suspend fun decrementMerchantReels(id: String)
    @Query("SELECT * FROM products WHERE id = :id")
    suspend fun getProductById(id: String): ProductEntity?
    @Query("SELECT * FROM products WHERE id = :id LIMIT 1")
    fun observeProductById(id: String): Flow<ProductEntity?>
    @Query("SELECT * FROM products WHERE id IN (:ids)")
    suspend fun getProductsByIds(ids: List<String>): List<ProductEntity>
    @Query("SELECT * FROM products WHERE id IN (:ids) ORDER BY dateAdded DESC LIMIT 500")
    fun observeProductsByIds(ids: List<String>): Flow<List<ProductEntity>>
    @Query("SELECT * FROM products WHERE merchantId = :merchantId ORDER BY dateAdded DESC")
    fun getProductsByMerchant(merchantId: String): Flow<List<ProductEntity>>
    @Query("SELECT * FROM products WHERE merchantId = :merchantId ORDER BY dateAdded DESC LIMIT :limit")
    fun getRecentProductsByMerchant(merchantId: String, limit: Int): Flow<List<ProductEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProduct(product: ProductEntity)
    @Update
    suspend fun updateProduct(product: ProductEntity)
    @Delete
    suspend fun deleteProduct(product: ProductEntity)
    @Query("DELETE FROM products WHERE id = :id")
    suspend fun deleteProductById(id: String)
    // H3 ghost sweep: rows at/older than the fetched window that the server
    // no longer returns are server-deleted products. local_ pending uploads
    // and non-approved rows (pending/rejected moderation) are exempt.
    @Query("DELETE FROM products WHERE id NOT IN (:ids) AND dateAdded <= :maxDateAdded AND substr(id, 1, 6) <> 'local_' AND moderationStatus IN ('approved', 'unknown')")
    suspend fun deleteGhostProducts(ids: List<String>, maxDateAdded: Long)
    // H3 ghost sweep for reels (mirrors deleteGhostProducts): rows inside
    // the fetched window that the server no longer returns are deleted;
    // pending local uploads (reel_outbox rows) are exempt.
    @Query("DELETE FROM reels WHERE id NOT IN (:ids) AND dateAdded <= :maxDateAdded AND substr(id, 1, 6) <> 'local_' AND isVisible = 1 AND NOT EXISTS (SELECT 1 FROM reel_outbox WHERE reel_outbox.id = reels.id)")
    suspend fun deleteGhostReels(ids: List<String>, maxDateAdded: Long)
    // G-05: window-BETWEEN sweeps — only rows *inside* the fetched page's
    // date window were actually compared against the server response.
    @Query("DELETE FROM products WHERE id NOT IN (:ids) AND dateAdded BETWEEN :minDateAdded AND :maxDateAdded AND substr(id, 1, 6) <> 'local_' AND moderationStatus IN ('approved', 'unknown')")
    suspend fun deleteGhostProductsInWindow(ids: List<String>, minDateAdded: Long, maxDateAdded: Long)
    @Query("DELETE FROM reels WHERE id NOT IN (:ids) AND dateAdded BETWEEN :minDateAdded AND :maxDateAdded AND substr(id, 1, 6) <> 'local_' AND isVisible = 1 AND NOT EXISTS (SELECT 1 FROM reel_outbox WHERE reel_outbox.id = reels.id)")
    suspend fun deleteGhostReelsInWindow(ids: List<String>, minDateAdded: Long, maxDateAdded: Long)
    // G-40 retention caps (run from SyncWorker): keep newest N synced rows.
    @Query("DELETE FROM products WHERE substr(id,1,6) <> 'local_' AND id NOT IN (SELECT id FROM products WHERE substr(id,1,6) <> 'local_' ORDER BY dateAdded DESC, id DESC LIMIT :keep)")
    suspend fun trimSyncedProducts(keep: Int = 2000)
    @Query("DELETE FROM reels WHERE id NOT IN (SELECT id FROM reels ORDER BY dateAdded DESC, id DESC LIMIT :keep) AND NOT EXISTS (SELECT 1 FROM reel_outbox WHERE reel_outbox.id = reels.id)")
    suspend fun trimSyncedReels(keep: Int = 2000)
    @Query("DELETE FROM comments WHERE id NOT IN (SELECT id FROM comments ORDER BY timestamp DESC LIMIT :keep)")
    suspend fun trimComments(keep: Int = 2000)
    @Query("DELETE FROM messages WHERE status = 'SENT' AND id NOT IN (SELECT id FROM messages WHERE status = 'SENT' ORDER BY timestamp DESC LIMIT :keep)")
    suspend fun trimSentMessages(keep: Int = 10000)
    @Query("DELETE FROM local_notifications WHERE id NOT IN (SELECT id FROM local_notifications ORDER BY createdAt DESC LIMIT :keep)")
    suspend fun trimNotifications(keep: Int = 200)
    @Query("DELETE FROM chat_history WHERE id NOT IN (SELECT id FROM chat_history ORDER BY timestamp DESC LIMIT :keep)")
    suspend fun trimChatHistory(keep: Int = 500)
    @androidx.room.Transaction
    suspend fun trimAllCaches() {
        trimSyncedProducts(); trimSyncedReels(); trimComments()
        trimSentMessages(); trimNotifications(); trimChatHistory()
    }
    @Query("SELECT * FROM reels WHERE isDeleted = 0 AND isVisible = 1 AND id NOT LIKE 'demo-%' AND merchantId NOT LIKE 'demo-%' ORDER BY dateAdded DESC")
    fun getAllReels(): Flow<List<ReelEntity>>
    @Query("SELECT * FROM reels WHERE isDeleted = 0 AND isVisible = 1 AND id NOT LIKE 'demo-%' AND merchantId NOT LIKE 'demo-%' ORDER BY dateAdded DESC, id DESC LIMIT :limit")
    fun getAllReelsLimited(limit: Int): Flow<List<ReelEntity>>
    @Query("SELECT * FROM reels WHERE id = :id")
    suspend fun getReelById(id: String): ReelEntity?
    // Batch lookup for a whole page (avoids one query per reel).
    @Query("SELECT * FROM reels WHERE id IN (:ids)")
    suspend fun getReelsByIds(ids: List<String>): List<ReelEntity>
    @Query("SELECT * FROM reels WHERE id = :id LIMIT 1")
    fun observeReelById(id: String): Flow<ReelEntity?>
    @Query("SELECT * FROM reels WHERE id IN (:ids) ORDER BY dateAdded DESC LIMIT 500")
    fun observeReelsByIds(ids: List<String>): Flow<List<ReelEntity>>
    @Query("SELECT * FROM reels WHERE isDeleted = 0 AND isVisible = 1 AND id NOT LIKE 'demo-%' AND merchantId NOT LIKE 'demo-%' ORDER BY dateAdded DESC, id DESC LIMIT 1")
    fun observeFirstVisibleReel(): Flow<ReelEntity?>
    @Query("SELECT * FROM reels WHERE isDeleted = 0 AND isVisible = 1 AND id NOT LIKE 'demo-%' AND merchantId NOT LIKE 'demo-%' ORDER BY dateAdded DESC, id DESC LIMIT :limit")
    fun getRecentVisibleReels(limit: Int): Flow<List<ReelEntity>>
    @Query("SELECT COUNT(*) FROM reels WHERE isDeleted = 0 AND isVisible = 1 AND id NOT LIKE 'demo-%' AND merchantId NOT LIKE 'demo-%'")
    fun observeVisibleReelCount(): Flow<Int>
    @Query("SELECT * FROM reels WHERE isDeleted = 0 AND isVisible = 1 AND id NOT LIKE 'demo-%' AND merchantId NOT LIKE 'demo-%' ORDER BY dateAdded DESC, id DESC")
    fun getPagedVisibleReels(): PagingSource<Int, ReelEntity>
    @Query("SELECT * FROM reels WHERE merchantId = :merchantId ORDER BY dateAdded DESC")
    fun getReelsByMerchant(merchantId: String): Flow<List<ReelEntity>>
    @Query("SELECT * FROM reels WHERE merchantId = :merchantId AND isDeleted = 0 AND isVisible = 1 ORDER BY dateAdded DESC LIMIT :limit")
    fun getRecentReelsByMerchant(merchantId: String, limit: Int): Flow<List<ReelEntity>>
    @Query("SELECT * FROM reels WHERE merchantId = :merchantId AND isDeleted = 0 ORDER BY dateAdded DESC LIMIT :limit")
    fun getRecentOwnerReelsByMerchant(merchantId: String, limit: Int): Flow<List<ReelEntity>>
    @Query("SELECT * FROM reels ORDER BY dateAdded DESC")
    suspend fun getAllReelsSync(): List<ReelEntity>
    @Query("SELECT * FROM reels WHERE productId = :productId ORDER BY dateAdded DESC LIMIT :limit")
    suspend fun getReelsByProductId(productId: String, limit: Int = 500): List<ReelEntity>
    @Query("SELECT * FROM reels ORDER BY dateAdded DESC LIMIT :limit")
    suspend fun getAllReelsSync(limit: Int): List<ReelEntity>
    @Query("SELECT * FROM reels WHERE merchantId = :merchantId AND isDeleted = 0 AND TRIM(videoUri) <> '' AND videoUri NOT LIKE 'http://%' AND videoUri NOT LIKE 'https://%' AND NOT EXISTS (SELECT 1 FROM reel_outbox WHERE reel_outbox.id = reels.id) ORDER BY dateAdded DESC LIMIT :limit")
    suspend fun getLocalReelsNeedingOutbox(merchantId: String, limit: Int = 500): List<ReelEntity>
    @Query("SELECT COUNT(*) FROM reels WHERE id != :exceptId AND videoUri = :uri")
    suspend fun countReelVideoUriReferences(uri: String, exceptId: String): Int
    @Query("SELECT COUNT(*) FROM reel_outbox WHERE id != :exceptId AND localVideoUri = :uri")
    suspend fun countReelOutboxUriReferences(uri: String, exceptId: String): Int
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReel(reel: ReelEntity)
    @Query("UPDATE reels SET likesCount = :likesCount WHERE id = :reelId")
    suspend fun updateReelLikes(reelId: String, likesCount: Int)
    @Query("UPDATE reels SET viewsCount = :viewsCount WHERE id = :reelId")
    suspend fun updateReelViews(reelId: String, viewsCount: Int)

    @Query("UPDATE reels SET viewsCount = CASE WHEN viewsCount < 2147483647 THEN viewsCount + 1 ELSE viewsCount END WHERE id = :reelId")
    suspend fun incrementReelViews(reelId: String): Int

    @Query("UPDATE reels SET viewsCount = MAX(viewsCount, :viewsCount) WHERE id = :reelId")
    suspend fun updateReelViewsAtLeast(reelId: String, viewsCount: Int): Int
    @Delete
    suspend fun deleteReel(reel: ReelEntity)
    @Query("SELECT * FROM merchants WHERE id = :id")
    suspend fun getMerchantById(id: String): MerchantEntity?
    @Query("SELECT * FROM merchants WHERE email = :email LIMIT 1")
    suspend fun getMerchantByEmail(email: String): MerchantEntity?
    @Query("SELECT * FROM merchants WHERE id IN (:ids)")
    suspend fun getMerchantsByIds(ids: List<String>): List<MerchantEntity>
    @Query("SELECT * FROM local_credentials WHERE userId = :userId")
    suspend fun getLocalCredential(userId: String): LocalCredentialEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLocalCredential(credential: LocalCredentialEntity)
    @Query("SELECT COUNT(*) FROM merchants WHERE id NOT LIKE 'demo-%'")
    suspend fun getMerchantsCount(): Int
    @Query("SELECT COUNT(*) FROM products WHERE id NOT LIKE 'demo-%' AND merchantId NOT LIKE 'demo-%'")
    suspend fun getProductsCount(): Int
    @Query("SELECT * FROM merchants WHERE id NOT LIKE 'demo-%' ORDER BY name ASC")
    fun getAllMerchants(): Flow<List<MerchantEntity>>
    @Query("SELECT * FROM merchants WHERE id NOT LIKE 'demo-%' ORDER BY name ASC LIMIT :limit")
    fun getAllMerchantsLimited(limit: Int): Flow<List<MerchantEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMerchant(merchant: MerchantEntity)
    @Update
    suspend fun updateMerchant(merchant: MerchantEntity)
    @Query("SELECT * FROM chat_history ORDER BY timestamp ASC")
    fun getChatHistory(): Flow<List<ChatHistoryEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChatMessage(message: ChatHistoryEntity)
    @Query("DELETE FROM chat_history")
    suspend fun clearChatHistory()
    @Query("SELECT * FROM comments WHERE reelId = :reelId ORDER BY timestamp ASC")
    fun getCommentsForReel(reelId: String): Flow<List<CommentEntity>>
    @Query("SELECT * FROM comments WHERE id = :id LIMIT 1")
    suspend fun getCommentById(id: String): CommentEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertComment(comment: CommentEntity)
    @Query("DELETE FROM comments WHERE id = :id")
    suspend fun deleteCommentById(id: String)
    @Query("SELECT DISTINCT reelId FROM comments WHERE merchantId = :owner AND timestamp >= :since ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getOwnCommentReelIds(owner: String, since: Long, limit: Int = 50): List<String>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPendingDelete(item: PendingDeleteEntity)
    @Query("SELECT * FROM pending_deletes WHERE merchantId = :owner ORDER BY createdAt ASC LIMIT :limit")
    suspend fun getPendingDeletesForMerchant(owner: String, limit: Int = 100): List<PendingDeleteEntity>
    @Query("DELETE FROM pending_deletes WHERE id = :id")
    suspend fun deletePendingDelete(id: String)
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY conversationSeq ASC, timestamp ASC")
    fun getMessages(conversationId: String): Flow<List<MessageEntity>>
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY conversationSeq DESC, timestamp DESC LIMIT :limit")
    fun getRecentMessages(conversationId: String, limit: Int = 60): Flow<List<MessageEntity>>
    @Query("SELECT * FROM messages WHERE id = :id LIMIT 1")
    suspend fun findMessageById(id: String): MessageEntity?
    // One query for a whole page instead of one findMessageById() per message.
    @Query("SELECT id FROM messages WHERE id IN (:ids)")
    suspend fun findExistingMessageIds(ids: List<String>): List<String>
    @Query("SELECT MAX(conversationSeq) FROM messages WHERE conversationId = :conversationId")
    suspend fun maxConversationSeq(conversationId: String): Long?
    @Query("SELECT conversationSeq FROM messages WHERE conversationId = :conversationId AND conversationSeq > 0 ORDER BY conversationSeq DESC LIMIT 1")
    suspend fun latestConversationSeq(conversationId: String): Long?
    // Oldest local message (the cursor anchor for older-history pagination).
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND conversationSeq > 0 ORDER BY conversationSeq ASC, id ASC LIMIT 1")
    suspend fun oldestMessageRef(conversationId: String): MessageEntity?
    // H7 chat outbox: PENDING rows written before the REST send, flushed by
    // MessagingStore.flushPendingMessages with their stored idempotency key.
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND status = 'PENDING' AND (nextRetryAt = 0 OR nextRetryAt <= :now) ORDER BY timestamp ASC, id ASC")
    suspend fun getPendingMessages(conversationId: String, now: Long = System.currentTimeMillis()): List<MessageEntity>
    @Query("SELECT DISTINCT conversationId FROM messages WHERE status = 'PENDING' AND (nextRetryAt = 0 OR nextRetryAt <= :now)")
    suspend fun getConversationsWithPendingMessages(now: Long = System.currentTimeMillis()): List<String>
    @Query("UPDATE messages SET attemptCount = :attempts, nextRetryAt = :nextRetryAt, status = :status WHERE id = :id")
    suspend fun updateMessageRetryState(id: String, attempts: Int, nextRetryAt: Long, status: String)
    @Query("UPDATE conversations SET lastSeq = MAX(lastSeq, :seq) WHERE id = :convId")
    suspend fun updateConversationLastSeq(convId: String, seq: Long)
    @Query("UPDATE conversations SET historyExhausted = 1 WHERE id = :convId")
    suspend fun markConversationHistoryExhausted(convId: String)
    @Query("SELECT historyExhausted FROM conversations WHERE id = :convId LIMIT 1")
    suspend fun isHistoryExhausted(convId: String): Boolean?
    @Query("UPDATE conversations SET unreadCount = (SELECT COUNT(*) FROM messages WHERE conversationId = :convId AND senderId != :myId AND isRead = 0) WHERE id = :convId")
    suspend fun recomputeConversationUnread(convId: String, myId: String)
    @Query("DELETE FROM messages WHERE conversationId = :convId AND status = 'SENT' AND conversationSeq BETWEEN :minSeq AND :maxSeq AND id NOT IN (:ids)")
    suspend fun deleteMessagesInSeqWindow(convId: String, minSeq: Long, maxSeq: Long, ids: List<String>)
    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun deleteMessageById(id: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(messages: List<MessageEntity>)
    @Query("UPDATE messages SET isRead = 1 WHERE conversationId = :conversationId AND senderId != :myId")
    suspend fun markMessagesAsRead(conversationId: String, myId: String)
    @Query("SELECT * FROM conversations WHERE user1Id = :userId OR user2Id = :userId ORDER BY lastMessageAt DESC")
    fun getConversations(userId: String): Flow<List<ConversationEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertConversation(conversation: ConversationEntity)
    @Query("UPDATE conversations SET lastMessage = :msg, lastMessageAt = :time WHERE id = :convId")
    suspend fun updateConversationLastMessage(convId: String, msg: String, time: Long)
    @Query("UPDATE conversations SET lastMessage = :msg, lastMessageAt = :time WHERE id = :convId AND lastMessageAt <= :time")
    suspend fun updateConversationLastMessageIfNewer(convId: String, msg: String, time: Long)
    @Query("SELECT * FROM conversations WHERE (user1Id = :user1 AND user2Id = :user2) OR (user1Id = :user2 AND user2Id = :user1) ORDER BY (id LIKE 'local_%') ASC, lastMessageAt DESC LIMIT 1")
    suspend fun findConversationBetween(user1: String, user2: String): ConversationEntity?
    @Query("DELETE FROM conversations WHERE (user1Id = :owner OR user2Id = :owner) AND id NOT IN (:ids) AND substr(id,1,6) <> 'local_'")
    suspend fun deleteConversationsForOwnerNotIn(owner: String, ids: List<String>)
    @Query("DELETE FROM conversations WHERE (user1Id = :owner OR user2Id = :owner) AND substr(id,1,6) <> 'local_'")
    suspend fun deleteAllServerConversationsForOwner(owner: String)
    @Query("SELECT id FROM conversations WHERE substr(id,1,6) = 'local_' AND id NOT IN (SELECT DISTINCT conversationId FROM messages)")
    suspend fun getEmptyLocalConversationIds(): List<String>
    @Query("SELECT * FROM conversations WHERE id = :id")
    fun getConversationById(id: String): Flow<ConversationEntity?>
    @Query("UPDATE conversations SET unreadCount = 0 WHERE id = :convId")
    suspend fun resetConversationUnread(convId: String)
    @Query("UPDATE conversations SET unreadCount = unreadCount + 1 WHERE id = :convId")
    suspend fun incrementConversationUnread(convId: String)
    @Query("SELECT * FROM followers WHERE followerId = :myId AND followingId = :targetId")
    suspend fun getFollowRelation(myId: String, targetId: String): FollowerEntity?
    @Query("SELECT followingId FROM followers WHERE followerId = :myId")
    fun getFollowingIds(myId: String): Flow<List<String>>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFollower(follower: FollowerEntity)
    @Query("DELETE FROM followers WHERE followerId = :myId AND followingId = :targetId")
    suspend fun removeFollower(myId: String, targetId: String)
    @Query("SELECT COUNT(*) FROM followers WHERE followingId = :userId")
    fun getFollowerCountFlow(userId: String): Flow<Int>
    @Query("SELECT * FROM local_notifications ORDER BY createdAt DESC")
    fun getNotifications(): Flow<List<NotificationEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNotification(notification: NotificationEntity)
    @Query("UPDATE local_notifications SET isRead = 1 WHERE id = :id")
    suspend fun markNotificationAsRead(id: String)
    @Query("UPDATE local_notifications SET isRead = 1")
    suspend fun markAllNotificationsAsRead()
    @Query("DELETE FROM local_notifications WHERE id = :id")
    suspend fun deleteNotification(id: String)
    @Query("UPDATE reels SET isDeleted = 1 WHERE id = :reelId")
    suspend fun softDeleteReel(reelId: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReelOutbox(item: ReelOutboxEntity)
    @Query("SELECT * FROM reel_outbox WHERE id = :id")
    suspend fun getReelOutboxById(id: String): ReelOutboxEntity?
    @Query("SELECT * FROM reel_outbox WHERE status IN ('PENDING','UPLOADING') ORDER BY createdAt ASC")
    suspend fun getPendingReelOutbox(): List<ReelOutboxEntity>
    @Query("SELECT * FROM reel_outbox WHERE merchantId = :merchantId AND status IN ('PENDING','UPLOADING') ORDER BY createdAt ASC LIMIT :limit")
    suspend fun getPendingReelOutboxForMerchant(merchantId: String, limit: Int = 100): List<ReelOutboxEntity>
    @Query("UPDATE reel_outbox SET status = :status, updatedAt = :now WHERE id = :id")
    suspend fun updateReelOutboxStatus(id: String, status: String, now: Long = System.currentTimeMillis())
    @Query("UPDATE reel_outbox SET status = 'PENDING', failureReason = :reason, retryCount = retryCount + 1, updatedAt = :now WHERE id = :id")
    suspend fun markReelOutboxRetryable(id: String, reason: String, now: Long = System.currentTimeMillis())
    @Query("UPDATE reel_outbox SET status = 'FAILED', failureReason = :reason, retryCount = retryCount + 1, updatedAt = :now WHERE id = :id")
    suspend fun markReelOutboxFailed(id: String, reason: String, now: Long = System.currentTimeMillis())
    @Query("UPDATE reel_outbox SET status = 'PENDING', failureReason = '', retryCount = 0, updatedAt = :now WHERE id = :id")
    suspend fun resetReelOutboxToPending(id: String, now: Long = System.currentTimeMillis())
    // G-07: stale recovery keeps retryCount (poison reels must still exhaust).
    @Query("UPDATE reel_outbox SET status = 'PENDING', failureReason = '', updatedAt = :now WHERE id = :id")
    suspend fun resetStaleReelOutboxToPending(id: String, now: Long = System.currentTimeMillis())
    @Query("UPDATE reel_outbox SET presignObjectKey = :objectKey, presignSizeBytes = :sizeBytes, updatedAt = :now WHERE id = :id")
    suspend fun updateReelOutboxPresign(id: String, objectKey: String, sizeBytes: Long, now: Long = System.currentTimeMillis())
    @Query("UPDATE reel_outbox SET failureReason = :reason, updatedAt = :now WHERE id = :id")
    suspend fun updateReelOutboxFailureReason(id: String, reason: String, now: Long = System.currentTimeMillis())
    @Query("SELECT * FROM reel_outbox WHERE merchantId = :merchantId AND status = 'UPLOADING' AND updatedAt < :updatedBefore ORDER BY updatedAt ASC LIMIT :limit")
    suspend fun getStaleReelOutboxForMerchant(merchantId: String, updatedBefore: Long, limit: Int = 100): List<ReelOutboxEntity>
    @Query("UPDATE reel_outbox SET productId = :newProductId, updatedAt = :now WHERE productId = :oldProductId")
    suspend fun updateReelOutboxProductId(oldProductId: String, newProductId: String, now: Long = System.currentTimeMillis())
    @Query("DELETE FROM reel_outbox WHERE id = :id")
    suspend fun deleteReelOutbox(id: String)
    @Query("DELETE FROM reel_outbox")
    suspend fun clearReelOutbox()
    @Query("SELECT COUNT(*) FROM reel_outbox WHERE status IN ('PENDING','UPLOADING')")
    fun getPendingReelOutboxCount(): Flow<Int>
}
@Database(
    entities = [
        ProductEntity::class,
        ReelEntity::class,
        ReelOutboxEntity::class,
        MerchantEntity::class,
        LocalCredentialEntity::class,
        ChatHistoryEntity::class,
        CommentEntity::class,
        MessageEntity::class,
        ConversationEntity::class,
        FollowerEntity::class,
        NotificationEntity::class,
        PendingDeleteEntity::class
    ],
    version = 24,
    exportSchema = true
)
@androidx.room.TypeConverters(Converters::class)
abstract class ShopDatabase : RoomDatabase() {
    abstract fun shopDao(): ShopDao
    companion object {
        @Volatile
        private var INSTANCE: ShopDatabase? = null
        fun getDatabase(context: android.content.Context): ShopDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE?.let { return it }
                val builder = androidx.room.Room.databaseBuilder(
                    context.applicationContext,
                    ShopDatabase::class.java,
                    "ghassanstore_db"
                )
                .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24)
                // M-25: demo-row cleanup used to run on every onOpen; it is a
                // one-time statement in MIGRATION_23_24 now.
                builder.fallbackToDestructiveMigrationFrom(true, 1, 2, 3, 4)
                if (BuildConfig.DEBUG) {
                    builder.fallbackToDestructiveMigrationOnDowngrade(true)
                }
                val instance = builder.build()
                INSTANCE = instance
                instance
            }
        }
    }
}
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `ai_cache` (
                `cacheKey` TEXT NOT NULL PRIMARY KEY,
                `cacheType` TEXT NOT NULL,
                `jsonPayload` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL,
                `expiresAt` INTEGER NOT NULL,
                `version` INTEGER NOT NULL DEFAULT 1
            )
        """.trimIndent())
    }
}
val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `reels` ADD COLUMN `isDeleted` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `reels` ADD COLUMN `isVisible` INTEGER NOT NULL DEFAULT 1")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `messages` (
                `id` TEXT NOT NULL PRIMARY KEY,
                `conversationId` TEXT NOT NULL,
                `senderId` TEXT NOT NULL,
                `messageText` TEXT NOT NULL DEFAULT '',
                `messageType` TEXT NOT NULL DEFAULT 'text',
                `mediaUrl` TEXT NOT NULL DEFAULT '',
                `isRead` INTEGER NOT NULL DEFAULT 0,
                `timestamp` INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `conversations` (
                `id` TEXT NOT NULL PRIMARY KEY,
                `user1Id` TEXT NOT NULL,
                `user2Id` TEXT NOT NULL,
                `otherUserName` TEXT NOT NULL DEFAULT '',
                `otherUserAvatar` TEXT NOT NULL DEFAULT '',
                `lastMessage` TEXT NOT NULL DEFAULT '',
                `lastMessageAt` INTEGER NOT NULL,
                `unreadCount` INTEGER NOT NULL DEFAULT 0,
                `isOnline` INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `followers` (
                `id` TEXT NOT NULL PRIMARY KEY,
                `followerId` TEXT NOT NULL,
                `followingId` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `local_notifications` (
                `id` TEXT NOT NULL PRIMARY KEY,
                `title` TEXT NOT NULL,
                `body` TEXT NOT NULL,
                `type` TEXT NOT NULL DEFAULT 'INFO',
                `isRead` INTEGER NOT NULL DEFAULT 0,
                `metadataJson` TEXT NOT NULL DEFAULT '',
                `createdAt` INTEGER NOT NULL
            )
        """.trimIndent())
    }
}
val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `products` ADD COLUMN `latitude` REAL NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `products` ADD COLUMN `longitude` REAL NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `products` ADD COLUMN `address` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `products` ADD COLUMN `commercialZone` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `products` ADD COLUMN `facebookLink` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `products` ADD COLUMN `instagramLink` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `products` ADD COLUMN `whatsappNumber` TEXT NOT NULL DEFAULT ''")
    }
}
val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `local_credentials` (
                `userId` TEXT NOT NULL,
                `passwordHash` TEXT NOT NULL,
                `updatedAt` INTEGER NOT NULL,
                PRIMARY KEY(`userId`)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE `merchants_new` (
                `id` TEXT NOT NULL,
                `name` TEXT NOT NULL,
                `phone` TEXT NOT NULL,
                `email` TEXT NOT NULL,
                `avatarUri` TEXT NOT NULL,
                `coverUri` TEXT NOT NULL,
                `followersCount` INTEGER NOT NULL,
                `productsCount` INTEGER NOT NULL,
                `reelsCount` INTEGER NOT NULL,
                `isGoogleAccount` INTEGER NOT NULL,
                `isBanned` INTEGER NOT NULL,
                `isVerified` INTEGER NOT NULL,
                `hasSubscription` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
        """.trimIndent())
        db.execSQL("""
            INSERT INTO `merchants_new` (
                `id`,`name`,`phone`,`email`,`avatarUri`,`coverUri`,
                `followersCount`,`productsCount`,`reelsCount`,`isGoogleAccount`,
                `isBanned`,`isVerified`,`hasSubscription`
            )
            SELECT `id`,`name`,`phone`,`email`,`avatarUri`,`coverUri`,
                   `followersCount`,`productsCount`,`reelsCount`,`isGoogleAccount`,
                   `isBanned`,`isVerified`,`hasSubscription`
            FROM `merchants`
        """.trimIndent())
        db.execSQL("DROP TABLE `merchants`")
        db.execSQL("ALTER TABLE `merchants_new` RENAME TO `merchants`")
    }
}
val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `products` ADD COLUMN `barcodeValue` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `products` ADD COLUMN `barcodeImageUri` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `products` ADD COLUMN `barcodeType` TEXT NOT NULL DEFAULT ''")
    }
}
val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `idempotencyKey` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `status` TEXT NOT NULL DEFAULT 'SENT'")
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `conversationSeq` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `conversations` ADD COLUMN `lastSeq` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX IF NOT EXISTS `idx_messages_idempotency` ON `messages`(`idempotencyKey`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `idx_messages_conv_seq` ON `messages`(`conversationId`, `conversationSeq` ASC)")
    }
}
val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `durationSeconds` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `fileName` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `fileSize` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `mimeType` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `thumbnailUrl` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `productJson` TEXT NOT NULL DEFAULT ''")
    }
}
val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_merchantId` ON `products` (`merchantId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_category` ON `products` (`category`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_reels_merchantId` ON `reels` (`merchantId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_comments_reelId` ON `comments` (`reelId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_conversationId` ON `messages` (`conversationId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_idempotencyKey` ON `messages` (`idempotencyKey`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_conversationId_conversationSeq` ON `messages` (`conversationId`, `conversationSeq`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_conversations_user1Id_user2Id` ON `conversations` (`user1Id`, `user2Id`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_followers_followerId` ON `followers` (`followerId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_followers_followingId` ON `followers` (`followingId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_ai_cache_cacheType` ON `ai_cache` (`cacheType`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_ai_cache_expiresAt` ON `ai_cache` (`expiresAt`)")
    }
}
val MIGRATION_13_14 = object : Migration(13, 14) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `comments` ADD COLUMN `imageUrl` TEXT NOT NULL DEFAULT ''")
    }
}
val MIGRATION_14_15 = object : Migration(14, 15) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_dateAdded` ON `products` (`dateAdded`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_merchantId_dateAdded` ON `products` (`merchantId`, `dateAdded`)")
    }
}
val MIGRATION_15_16 = object : Migration(15, 16) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `reel_outbox` (
                `id` TEXT NOT NULL,
                `productId` TEXT NOT NULL DEFAULT '',
                `localVideoUri` TEXT NOT NULL,
                `description` TEXT NOT NULL DEFAULT '',
                `merchantId` TEXT NOT NULL,
                `merchantName` TEXT NOT NULL DEFAULT '',
                `merchantAvatar` TEXT NOT NULL DEFAULT '',
                `status` TEXT NOT NULL DEFAULT 'PENDING',
                `failureReason` TEXT NOT NULL DEFAULT '',
                `retryCount` INTEGER NOT NULL DEFAULT 0,
                `createdAt` INTEGER NOT NULL,
                `updatedAt` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_reel_outbox_status` ON `reel_outbox` (`status`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_reel_outbox_merchantId` ON `reel_outbox` (`merchantId`)")
    }
}

val MIGRATION_16_17 = object : Migration(16, 17) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_reels_isDeleted_isVisible_dateAdded_id` ON `reels` (`isDeleted`, `isVisible`, `dateAdded`, `id`)")
    }
}

val MIGRATION_17_18 = object : Migration(17, 18) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_dateAdded_id` ON `products` (`dateAdded`, `id`)")
    }
}

val MIGRATION_18_19 = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_category_dateAdded_id` ON `products` (`category`, `dateAdded`, `id`)")
    }
}

val MIGRATION_19_20 = object : Migration(19, 20) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Older Room rows carry no trustworthy moderation state. Keep them
        // hidden until a server feed/detail response confirms the current state.
        db.execSQL("ALTER TABLE `products` ADD COLUMN `isVisible` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `products` ADD COLUMN `moderationStatus` TEXT NOT NULL DEFAULT 'unknown'")
    }
}

val MIGRATION_20_21 = object : Migration(20, 21) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `merchants` ADD COLUMN `accountType` TEXT NOT NULL DEFAULT 'personal'")
        db.execSQL("ALTER TABLE `merchants` ADD COLUMN `storeDescription` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `merchants` ADD COLUMN `storeAddress` TEXT NOT NULL DEFAULT ''")
    }
}

val MIGRATION_21_22 = object : Migration(21, 22) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Legacy non-canonical indexes were created by old migrations in addition
        // to the ones Room derives from the entity. Room compares the index set
        // strictly, so upgrading installs failed validation ("Migration didn't
        // properly handle: messages").
        db.execSQL("DROP INDEX IF EXISTS `idx_messages_idempotency`")
        db.execSQL("DROP INDEX IF EXISTS `idx_messages_conv_seq`")
    }
}

val MIGRATION_22_23 = object : Migration(22, 23) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `merchants` ADD COLUMN `storeResponseTime` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `merchants` ADD COLUMN `storePaymentInfo` TEXT NOT NULL DEFAULT ''")
    }
}

val MIGRATION_23_24 = object : Migration(23, 24) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Outbox poison control + history flags (G-08/G-09/G-41).
        db.execSQL("ALTER TABLE `products` ADD COLUMN `attemptCount` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `products` ADD COLUMN `nextRetryAt` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `attemptCount` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `messages` ADD COLUMN `nextRetryAt` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `conversations` ADD COLUMN `historyExhausted` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `local_notifications` ADD COLUMN `ownerId` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `reel_outbox` ADD COLUMN `presignObjectKey` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `reel_outbox` ADD COLUMN `presignSizeBytes` INTEGER NOT NULL DEFAULT 0")
        // Backfill lastSeq from local maxima so catch-up has a sane floor.
        db.execSQL("UPDATE `conversations` SET `lastSeq` = COALESCE((SELECT MAX(`conversationSeq`) FROM `messages` WHERE `messages`.`conversationId` = `conversations`.`id`), 0) WHERE `lastSeq` = 0")
        // Unique idempotency keys: backfill legacy '' keys with the row id,
        // drop the old non-unique index, recreate as UNIQUE (same name).
        db.execSQL("UPDATE `messages` SET `idempotencyKey` = `id` WHERE `idempotencyKey` = ''")
        db.execSQL("DROP INDEX IF EXISTS `index_messages_idempotencyKey`")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_messages_idempotencyKey` ON `messages` (`idempotencyKey`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_isVisible_moderationStatus_dateAdded_id` ON `products` (`isVisible`, `moderationStatus`, `dateAdded`, `id`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_reels_productId` ON `reels` (`productId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_reel_outbox_merchantId_status_createdAt` ON `reel_outbox` (`merchantId`, `status`, `createdAt`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_conversationId_status_timestamp` ON `messages` (`conversationId`, `status`, `timestamp`)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `pending_deletes` (
                `id` TEXT NOT NULL,
                `reelId` TEXT NOT NULL,
                `commentId` TEXT NOT NULL,
                `merchantId` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_deletes_merchantId` ON `pending_deletes` (`merchantId`)")
        // M-25: one-time demo cleanup (was on every DB open).
        db.execSQL("DELETE FROM `products` WHERE `id` LIKE 'demo-%' OR `merchantId` LIKE 'demo-%'")
        db.execSQL("DELETE FROM `reels` WHERE `id` LIKE 'demo-%' OR `merchantId` LIKE 'demo-%'")
        db.execSQL("DELETE FROM `merchants` WHERE `id` LIKE 'demo-%'")
        // H deleted the ai_cache entity: drop the legacy table (v24 has
        // never shipped, so replacing the earlier purge is safe).
        db.execSQL("DROP TABLE IF EXISTS `ai_cache`")
    }
}
