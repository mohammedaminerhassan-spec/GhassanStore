package com.ghassanstore.app.data.repository
import android.content.Context
import com.ghassanstore.app.core.common.ApplicationScope
import com.ghassanstore.app.core.security.SecureStorage
import com.ghassanstore.app.data.database.ChatHistoryEntity
import com.ghassanstore.app.data.database.MerchantEntity
import com.ghassanstore.app.data.database.ProductEntity
import com.ghassanstore.app.data.database.ReelEntity
import com.ghassanstore.app.data.database.ShopDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton
enum class LoginResult { SUCCESS, INVALID_GMAIL, USER_NOT_FOUND, WRONG_PASSWORD, GOOGLE_ACCOUNT, NETWORK_ERROR, ACCOUNT_SUSPENDED, TOO_MANY_REQUESTS }
enum class SignupResult { SUCCESS, INVALID_GMAIL, ALREADY_EXISTS, WEAK_PASSWORD, NETWORK_ERROR }
@Singleton
class ShopRepository @Inject constructor(
    private val context: Context,
    private val shopDao: ShopDao,
    private val secureStorage: SecureStorage,
    @ApplicationScope private val appScope: CoroutineScope,
    private val aiApiService: com.ghassanstore.app.data.ai.remote.AiApiService,
    @com.ghassanstore.app.core.di.StorageClient private val storageClient: okhttp3.OkHttpClient,
    private val authApiService: com.ghassanstore.app.data.ai.remote.AuthApiService,
    private val payPalService: com.ghassanstore.app.data.ai.remote.PayPalApiService,
    private val chatWsClient: com.ghassanstore.app.data.websocket.ChatWebSocketClient? = null,
    private val draftRepository: DraftRepository,
    private val engagementRepository: EngagementRepository,
    private val ordersRepository: OrdersRepository,
    @javax.inject.Named("refresh_client") private val refreshClient: okhttp3.OkHttpClient
) {
    private val session = SessionState(
        context, shopDao, secureStorage, appScope,
        draftRepository, engagementRepository, ordersRepository, chatWsClient
    )
    private val media = MediaStore(context, aiApiService, session, storageClient)
    private val auth = AuthStore(context, shopDao, secureStorage, appScope, authApiService, session, refreshClient)
    private val products = ProductStore(shopDao, context, secureStorage, appScope, aiApiService, session, media, ordersRepository)
    private val merchants = MerchantStore(shopDao, context, aiApiService, secureStorage)
    private val reels = ReelStore(shopDao, context, secureStorage, aiApiService, session, media)
    private val social = SocialStore(shopDao, aiApiService, appScope, session, media, engagementRepository)
    private val messaging = MessagingStore(shopDao, aiApiService, session, chatWsClient)
    private val sync = SyncStore(shopDao, context, aiApiService, session, media)
    init {
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) { session.restoreSession() }
    }
    val currentUser: StateFlow<MerchantEntity?> get() = session.currentUser
    val sessionResolved: StateFlow<Boolean> get() = session.sessionResolved
    fun getStoredCursor(feed: String): String? = session.getStoredCursor(feed)
    fun storeCursor(feed: String, cursor: String?) = session.storeCursor(feed, cursor)
    fun isValidEmail(email: String): Boolean = auth.isValidEmail(email)
    suspend fun checkEmailExists(email: String): Boolean = auth.checkEmailExists(email)
    suspend fun performEmailPasswordLogin(login: String, password: String): LoginResult =
        auth.performEmailPasswordLogin(login, password)
    suspend fun performEmailPasswordSignup(email: String, name: String, phone: String, password: String): SignupResult =
        auth.performEmailPasswordSignup(email, name, phone, password)
    suspend fun performGoogleLogin(idToken: String, email: String, name: String, avatarUrl: String): Boolean =
        auth.performGoogleLogin(idToken, email, name, avatarUrl)
    suspend fun performFacebookLogin(firebaseIdToken: String): Boolean =
        auth.performFacebookLogin(firebaseIdToken)
    suspend fun fetchMe(): com.ghassanstore.app.data.ai.remote.UserDto? = auth.fetchMe()
    suspend fun deleteAccount(password: String? = null): Boolean = auth.deleteAccount(password)
    fun logout() = auth.logout()
    suspend fun tryRefreshTokenSilently(failedToken: String? = null): Boolean = auth.tryRefreshTokenSilently(failedToken)
    suspend fun updateProfile(name: String, phone: String, avatar: String, cover: String, responseTime: String? = null, paymentInfo: String? = null) {
        val existing = currentUser.value
        val avatarIsLocal = avatar.startsWith("content://") || avatar.startsWith("file://") || avatar.startsWith("/")
        val coverIsLocal = cover.startsWith("content://") || cover.startsWith("file://") || cover.startsWith("/")
        val (uploadedAvatar, uploadedCover) = kotlinx.coroutines.coroutineScope {
            val avatarDeferred = async {
                if (avatar.isNotBlank() && avatarIsLocal) media.uploadToCdn(avatar, "avatar") else avatar
            }
            val coverDeferred = async {
                if (cover.isNotBlank() && coverIsLocal) media.uploadToCdn(cover, "avatar") else cover
            }
            avatarDeferred.await() to coverDeferred.await()
        }
        val finalAvatar = if (avatarIsLocal && uploadedAvatar.isBlank()) existing?.avatarUri.orEmpty() else uploadedAvatar
        val finalCover = if (coverIsLocal && uploadedCover.isBlank()) existing?.coverUri.orEmpty() else uploadedCover
        auth.updateProfile(name, phone, finalAvatar, finalCover, responseTime, paymentInfo)
    }
    suspend fun activateProfessionalMode(
        storeName: String,
        storeDescription: String,
        storeAddress: String,
        avatarUri: String,
        coverUri: String
    ): Result<MerchantEntity> {
        val uploadedAvatar = if (avatarUri.isNotBlank()) media.uploadToCdn(avatarUri, "avatar") else ""
        val uploadedCover = if (coverUri.isNotBlank()) media.uploadToCdn(coverUri, "avatar") else ""
        return auth.activateProfessionalMode(
            storeName = storeName,
            storeDescription = storeDescription,
            storeAddress = storeAddress,
            avatarUri = uploadedAvatar,
            coverUri = uploadedCover
        )
    }
    suspend fun deactivateProfessionalMode(): Result<MerchantEntity> = auth.deactivateProfessionalMode()
    suspend fun updatePremiumStatus(planId: String, active: Boolean) =
        auth.updatePremiumStatus(planId, active)
    suspend fun checkPremiumStatus(userId: String): Boolean = auth.checkPremiumStatus(userId)
    suspend fun requestPasswordResetByEmail(email: String): Boolean =
        auth.requestPasswordResetByEmail(email)
    suspend fun verifyPasswordResetCode(email: String, code: String): Boolean =
        auth.verifyPasswordResetCode(email, code)
    fun getAllProducts(): Flow<List<ProductEntity>> = products.getAllProducts()
    fun getRecentProducts(limit: Int = 300): Flow<List<ProductEntity>> = products.getRecentProducts(limit)
    fun getPagedLocalProducts(category: String, query: String = ""): Flow<androidx.paging.PagingData<ProductEntity>> =
        products.getPagedProducts(category, query)
    fun observeProductById(id: String): Flow<ProductEntity?> = shopDao.observeProductById(id)
    fun observeProductsByIds(ids: List<String>): Flow<List<ProductEntity>> = shopDao.observeProductsByIds(ids)
    fun observeReelsByIds(ids: List<String>): Flow<List<ReelEntity>> = shopDao.observeReelsByIds(ids)
    fun getProductsByMerchant(merchantId: String): Flow<List<ProductEntity>> =
        products.getProductsByMerchant(merchantId)
    fun getRecentProductsByMerchant(merchantId: String, limit: Int = 20): Flow<List<ProductEntity>> =
        shopDao.getRecentProductsByMerchant(merchantId, limit.coerceIn(1, 100))
    suspend fun addProduct(
        title: String,
        description: String,
        category: String,
        quantity: Int,
        price: Double,
        currency: String,
        logoUri: String,
        imagesUris: String = "",
        reelsUri: String,
        merchantPhone: String? = null,
        latitude: Double = 0.0,
        longitude: Double = 0.0,
        address: String = "",
        commercialZone: String = "",
        facebookLink: String = "",
        instagramLink: String = "",
        whatsappNumber: String = "",
        barcodeValue: String = "",
        barcodeImageUri: String = "",
        barcodeType: String = ""
    ) = products.addProduct(
        title, description, category, quantity, price, currency, logoUri, imagesUris,
        reelsUri, merchantPhone, latitude, longitude, address, commercialZone,
        facebookLink, instagramLink, whatsappNumber, barcodeValue, barcodeImageUri, barcodeType
    )
    suspend fun updateProduct(product: ProductEntity): Boolean = products.updateProduct(product)
    suspend fun purchaseProduct(id: String, count: Int): Boolean = products.purchaseProduct(id, count)
    suspend fun fetchProductById(productId: String): com.ghassanstore.app.data.database.ProductEntity? =
        products.fetchProductById(productId)
    suspend fun fetchCatalogProducts(
        category: String?,
        search: String?,
        cursor: String? = null
    ): Pair<List<ProductEntity>, String?> = products.fetchCatalogProducts(category, search, cursor)
    suspend fun deleteProduct(id: String) = products.deleteProduct(id)
    suspend fun syncProductsFromServer(
        maxPages: Int = 1,
        preserveCursor: Boolean = false
    ): Boolean = products.syncProductsFromServer(maxPages, preserveCursor)
    suspend fun loadMoreProducts(): Boolean = products.loadMoreProducts()
    fun hasMoreProductPages(): Boolean = products.hasMoreProductsPages()
    fun getAllMerchants(): Flow<List<MerchantEntity>> = merchants.getAllMerchants()
    suspend fun getMerchantProfile(id: String): MerchantEntity? = merchants.getMerchantProfile(id)
    fun getFollowerCount(userId: String): Flow<Int> = merchants.getFollowerCount(userId)
    suspend fun syncMerchantsFromServer(maxPages: Int = 1): Boolean =
        merchants.syncMerchantsFromServer(maxPages)
    suspend fun resetMerchantPagination() = merchants.resetPagination()
    fun hasMoreMerchantPages(): Boolean = merchants.hasMoreMerchantPages()
    fun getAllReels(): Flow<List<ReelEntity>> = reels.getAllReels()
    fun getRecentVisibleReels(limit: Int = 300): Flow<List<ReelEntity>> = reels.getRecentVisibleReels(limit)
    fun getPagedVisibleReels(): Flow<androidx.paging.PagingData<ReelEntity>> = reels.getPagedVisibleReels()
    fun observeReelById(id: String): Flow<ReelEntity?> = reels.observeReelById(id)
    fun observeVisibleReelCount(): Flow<Int> = reels.observeVisibleReelCount()
    suspend fun getReelById(id: String): ReelEntity? = reels.getReelById(id)
    suspend fun insertReel(reel: ReelEntity) = reels.insertReel(reel)
    suspend fun refreshReelRemoteUrls(
        reelId: String, videoUri: String, thumbnailUri: String, audioUri: String, isVisible: Boolean = false
    ) = reels.refreshReelRemoteUrls(reelId, videoUri, thumbnailUri, audioUri, isVisible)
    fun getReelsByMerchant(merchantId: String): Flow<List<ReelEntity>> =
        reels.getReelsByMerchant(merchantId)
    fun getRecentReelsByMerchant(merchantId: String, limit: Int = 20): Flow<List<ReelEntity>> =
        shopDao.getRecentReelsByMerchant(merchantId, limit.coerceIn(1, 100))
    fun getRecentOwnerReelsByMerchant(merchantId: String, limit: Int = 100): Flow<List<ReelEntity>> =
        shopDao.getRecentOwnerReelsByMerchant(merchantId, limit.coerceIn(1, 100))
    suspend fun addReelDirectly(productId: String, videoUri: String, description: String): Boolean =
        reels.addReelDirectly(productId, videoUri, description)
    suspend fun softDeleteReel(reelId: String) = reels.softDeleteReel(reelId)
    suspend fun updateReelDescription(reelId: String, newDescription: String) = reels.updateReelDescription(reelId, newDescription)
    suspend fun retryReelUpload(reelId: String) = reels.retryReelUpload(reelId)
    suspend fun reportReelView(reelId: String): Boolean = reels.reportReelView(reelId)
    suspend fun syncReelsFromServer(
        maxPages: Int = 1,
        preserveCursor: Boolean = false
    ): Boolean = reels.syncReelsFromServer(maxPages, preserveCursor)
    suspend fun resumePendingReelUploads(merchantId: String) =
        reels.resumePendingUploadsForMerchant(merchantId)
    suspend fun loadMoreReels(): Boolean = reels.loadMoreReels()
    fun hasMoreReelPages(): Boolean = reels.hasMoreReelsPages()
    fun getCommentsForReel(reelId: String): Flow<List<com.ghassanstore.app.data.database.CommentEntity>> =
        social.getCommentsForReel(reelId)
    suspend fun syncCommentsFromServer(reelId: String) = social.syncCommentsFromServer(reelId)
    suspend fun addComment(reelId: String, commentText: String, imageUri: android.net.Uri? = null): com.ghassanstore.app.data.database.CommentEntity =
        social.addComment(reelId, commentText, imageUri)
    suspend fun deleteComment(commentId: String): Boolean = social.deleteComment(commentId)
    suspend fun toggleReelLike(reelId: String, productId: String?, isLikedNow: Boolean? = null) =
        social.toggleReelLike(reelId, productId, isLikedNow)
    fun isReelLiked(reelId: String): Boolean = social.isReelLiked(reelId)
    fun getLikedReelIds(): Flow<Set<String>> = social.getLikedReelIds()
    fun getReelReactions(): Flow<Map<String, String>> = social.getReelReactions()
    suspend fun setReelReaction(reelId: String, reaction: String?) =
        social.setReelReaction(reelId, reaction)
    fun getReelReaction(reelId: String): String? = social.getReelReaction(reelId)
    fun getFollowingIds(): kotlinx.coroutines.flow.Flow<Set<String>> = social.getFollowingIds()
    suspend fun persistFollow(targetId: String, follow: Boolean) =
        social.persistFollow(targetId, follow)
    fun getChatHistory(): Flow<List<ChatHistoryEntity>> = messaging.getChatHistory()
    suspend fun sendChatMessage(sender: String, message: String) =
        messaging.sendChatMessage(sender, message)
    suspend fun clearChat() = messaging.clearChat()
    suspend fun getConversations(): com.ghassanstore.app.core.domain.Result<List<com.ghassanstore.app.data.ai.dto.MessageConversationDto>> =
        messaging.getConversations()
    suspend fun sendMessage(conversationId: String, message: String, idempotencyKey: String? = null): Boolean =
        messaging.sendMessage(conversationId, message, idempotencyKey)
    suspend fun sendProductMessage(conversationId: String, product: com.ghassanstore.app.domain.repository.ProductShare, idempotencyKey: String? = null): Boolean =
        messaging.sendProductMessage(conversationId, product, idempotencyKey)
    suspend fun sendVoiceMessage(conversationId: String, mediaUrl: String, durationSeconds: Int, idempotencyKey: String? = null): Boolean =
        messaging.sendVoiceMessage(conversationId, mediaUrl, durationSeconds, idempotencyKey)
    suspend fun sendLocationMessage(conversationId: String, lat: Double, lng: Double, address: String, name: String, idempotencyKey: String? = null): Boolean =
        messaging.sendLocationMessage(conversationId, lat, lng, address, name, idempotencyKey)
    suspend fun sendFileMessage(
        conversationId: String,
        mediaUrl: String,
        fileName: String,
        fileSize: Long,
        mimeType: String,
        idempotencyKey: String? = null
    ): Boolean = messaging.sendFileMessage(conversationId, mediaUrl, fileName, fileSize, mimeType, idempotencyKey)
    suspend fun markConversationAsRead(conversationId: String) =
        messaging.markConversationAsRead(conversationId)
    fun getConversation(conversationId: String): kotlinx.coroutines.flow.Flow<com.ghassanstore.app.data.ai.dto.MessageConversationDto?> =
        messaging.getConversation(conversationId)
    suspend fun getOrCreateConversation(
        userId: String,
        otherUserName: String = "",
        otherUserAvatar: String = ""
    ): String? = messaging.getOrCreateConversation(userId, otherUserName, otherUserAvatar)
    suspend fun saveIncomingMessage(conversationId: String, message: com.ghassanstore.app.data.websocket.ChatMessageDto) =
        messaging.saveIncomingMessage(conversationId, message)
    suspend fun syncMessagesFromServer(conversationId: String, limit: Int = 100) =
        messaging.syncMessagesFromServer(conversationId, limit)
    suspend fun loadOlderMessages(conversationId: String, limit: Int = 100): Int =
        messaging.loadOlderMessages(conversationId, limit)
    fun widenRecentWindow() {
        messaging.widenRecentWindow()
    }
    fun getMessages(conversationId: String) = messaging.getMessages(conversationId)
    suspend fun uploadMedia(
        fileUri: String,
        mimeType: String,
        privateMedia: Boolean = false,
        onProgress: ((Float) -> Unit)? = null
    ): String? = media.uploadMedia(fileUri, mimeType, privateMedia, onProgress)
    suspend fun uploadToCdn(
        localUri: String,
        kind: String = "product",
        onProgress: ((Float) -> Unit)? = null,
        existingPresignKey: String = "",
        existingPresignSize: Long = 0L,
        onPresigned: ((objectKey: String, sizeBytes: Long) -> Unit)? = null
    ): String =
        media.uploadToCdn(localUri, kind, onProgress, existingPresignKey, existingPresignSize, onPresigned)
    suspend fun createReelOnServer(
        reelId: String,
        productId: String,
        videoUrl: String,
        description: String,
        thumbnailUrl: String = videoUrl,
        audioUrl: String = "",
        moderationFrameUrls: List<String> = emptyList()
    ): Boolean = media.createReelOnServer(
        reelId, productId, videoUrl, description, thumbnailUrl, audioUrl, moderationFrameUrls
    )
    suspend fun markReelVisible(reelId: String, visible: Boolean) = reels.markReelVisible(reelId, visible)
    suspend fun createReelOnServerDetailed(
        reelId: String,
        productId: String,
        videoUrl: String,
        description: String,
        thumbnailUrl: String = videoUrl,
        audioUrl: String = "",
        moderationFrameUrls: List<String> = emptyList()
    ): Pair<Int, com.ghassanstore.app.data.ai.dto.CreateReelResponseDto?> =
        media.createReelOnServerDetailed(
            reelId, productId, videoUrl, description, thumbnailUrl, audioUrl, moderationFrameUrls
        )
    fun cancelScheduledReelUpload(reelId: String) =
        com.ghassanstore.app.data.sync.SyncManager(context).cancelReelUpload(reelId)
    suspend fun flushOfflineQueue(): Boolean = sync.flushOfflineQueue()
    suspend fun flushPendingOrders(): Int = ordersRepository.flushPendingSync()
    suspend fun flushAllPendingMessages(): Int = messaging.flushAllPendingMessages()
    suspend fun flushPendingComments(): Int {
        val owner = session.currentUserValue()?.id ?: return 0
        val synced = social.flushAllPendingComments(owner)
        val deleted = social.flushPendingDeletes(owner)
        return synced + deleted
    }
    fun currentOwnerId(): String? = session.cachedOwnerIdValue() ?: session.currentUserValue()?.id
    suspend fun createCall(calleeId: String, callType: String): com.ghassanstore.app.data.ai.remote.CallDto? {
        return try {
            val resp = authApiService.createCall(
                com.ghassanstore.app.data.ai.remote.CallCreateRequestDto(calleeId, callType)
            )
            if (resp.isSuccessful) resp.body()?.call else null
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }
    suspend fun respondCall(callId: Long, action: String): Boolean {
        return try {
            authApiService.respondCall(
                callId,
                com.ghassanstore.app.data.ai.remote.CallRespondRequestDto(action)
            ).isSuccessful
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        }
    }
    suspend fun endCall(callId: Long): Boolean {
        return try {
            authApiService.endCall(callId).isSuccessful
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        }
    }
}
