package com.example.ui.viewmodel
import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.paging.cachedIn
import com.example.core.security.StorageKeys
import com.example.data.database.CommentEntity
import com.example.data.database.MerchantEntity
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
import com.example.data.repository.EngagementRepository
import com.example.data.repository.ShopRepository
import com.example.data.ai.remote.AiApiService
import com.example.domain.usecase.ai.GetSalesCoachResponseUseCase
import com.example.data.ai.repository.PayPalRepositoryImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
@HiltViewModel
class ShopViewModel @Inject constructor(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
    val repository: ShopRepository,
    private val secureStorage: com.example.core.security.SecureStorage,
    private val engagementRepository: EngagementRepository,
    private val getSalesCoachResponse: GetSalesCoachResponseUseCase,
    payPalRepository: PayPalRepositoryImpl,
    private val aiApiService: AiApiService,
) : AndroidViewModel(application) {
    // Language has a single source of truth: AuthViewModel.appLanguage.
    // (A duplicate flow lived here and was only ever written at init.)
    private val paypal = ShopPayPalController(viewModelScope, secureStorage, payPalRepository)
    private val aiCoach = ShopAiCoachController(viewModelScope, getSalesCoachResponse, secureStorage)
    private val uploadTracker = ShopReelUploadTracker(viewModelScope)
    val currentUser: StateFlow<MerchantEntity?> = repository.currentUser
    // Sync failures used to be swallowed by empty catch blocks. They are now
    // surfaced here, following the same String? error-state pattern as the
    // other ViewModels, while the feed keeps serving its local Room cache.
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    fun clearError() { _error.value = null }
    suspend fun fetchCurrentAccount(): com.example.data.ai.remote.UserDto? = repository.fetchMe()
    // NOTE: the former allProducts/allReels 300-row StateFlows were deleted:
    // grep showed zero readers outside the deleted sortedReels combine below.
    // Feeds are paging-backed; per-merchant lists use the flows below.
    fun productsForMerchant(merchantId: String): Flow<List<ProductEntity>> =
        if (merchantId.isBlank()) flowOf(emptyList()) else repository.getRecentProductsByMerchant(merchantId, limit = 100)
    fun recentProductsForMerchant(merchantId: String, limit: Int = 100): Flow<List<ProductEntity>> =
        repository.getRecentProductsByMerchant(merchantId, limit.coerceIn(1, 100))
    fun recentReelsForMerchant(merchantId: String, limit: Int = 100): Flow<List<ReelEntity>> =
        repository.getRecentReelsByMerchant(merchantId, limit.coerceIn(1, 100))
    // Room emits only the pages the pager has requested. Previously the feed
    // observed a Flow<List<ReelEntity>>, materializing the entire growing table.
    val pagedReels = repository.getPagedVisibleReels().cachedIn(viewModelScope)
    val allMerchants: StateFlow<List<MerchantEntity>> = repository.getAllMerchants()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val reelUploadState: StateFlow<ReelUploadState?> = uploadTracker.reelUploadState
    val draftVideoUri: StateFlow<String?> =
        savedStateHandle.getStateFlow("draft_video_uri", null)
    fun setDraftVideoUri(uriString: String?) {
        savedStateHandle["draft_video_uri"] = uriString
    }
    fun startReelUpload(reelId: String) = uploadTracker.startReelUpload(reelId)
    fun updateReelUploadProgress(reelId: String, progress: Float) =
        uploadTracker.updateReelUploadProgress(reelId, progress)
    fun finishReelUpload() = uploadTracker.finishReelUpload()
    fun failReelUpload() = uploadTracker.failReelUpload()
    private val _followingIds = MutableStateFlow<Set<String>>(emptySet())
    val followingIds: StateFlow<Set<String>> = _followingIds.asStateFlow()
    fun toggleFollow(targetUserId: String) {
        // Atomic read-modify-write (the old toMutableSet() snapshot lost
        // concurrent toggles), optimistic apply, rollback on failure.
        val wasFollowing = _followingIds.value.contains(targetUserId)
        _followingIds.update { cur ->
            if (wasFollowing) cur - targetUserId else cur + targetUserId
        }
        viewModelScope.launch {
            try {
                repository.persistFollow(targetUserId, !wasFollowing)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _followingIds.update { cur ->
                    if (wasFollowing) cur + targetUserId else cur - targetUserId
                }
            }
        }
    }
    init {
        // The catalogue is NOT fetched here. The feed is paginated and the
        // server must not be asked for products before the user has signed
        // in: the catalogue is pulled once per session, one page at a time,
        // from onSessionChanged().
        viewModelScope.launch {
            repository.getFollowingIds().collect { ids ->
                _followingIds.value = ids
            }
        }
    }
    private var syncedUserId: String? = null
    fun onSessionChanged(userId: String?) {
        val marker = userId?.takeIf { it.isNotBlank() } ?: return
        if (syncedUserId == marker) return
        syncedUserId = marker
        productsExhausted = false
        reelsExhausted = false
        merchantsExhausted = false
        viewModelScope.launch(Dispatchers.IO) {
            // Independent first pages sync in parallel instead of serially
            // (was: merchants -> products -> reels wall-clock sum).
            kotlinx.coroutines.coroutineScope {
                val merchants = kotlinx.coroutines.async {
                    try {
                        repository.resetMerchantPagination()
                        repository.syncMerchantsFromServer(maxPages = 1)
                        if (!repository.hasMoreMerchantPages()) merchantsExhausted = true
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        _error.value = "تعذر مزامنة المتاجر، تحقق من الاتصال"
                    }
                }
                val products = kotlinx.coroutines.async {
                    try {
                        repository.syncProductsFromServer(maxPages = 1)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        _error.value = "تعذر مزامنة المنتجات، تحقق من الاتصال"
                    }
                }
                val reels = kotlinx.coroutines.async {
                    try {
                        repository.syncReelsFromServer(maxPages = 1)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        _error.value = "تعذر مزامنة الريلز، تحقق من الاتصال"
                    }
                }
                kotlinx.coroutines.awaitAll(merchants, products, reels)
            }
        }
    }
    fun onSessionEnded() {
        syncedUserId = null
        merchantsExhausted = false
        productsExhausted = false
        reelsExhausted = false
        loadingMoreMerchants = false
        loadingMoreProducts = false
        loadingMoreReels = false
    }

    // ---- Lazy pagination -------------------------------------------------
    // Each browse surface requests only one small page at its scroll boundary.
    private var loadingMoreMerchants = false
    private var merchantsExhausted = false
    fun loadMoreMerchants() {
        if (loadingMoreMerchants || merchantsExhausted) return
        loadingMoreMerchants = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                repository.syncMerchantsFromServer(maxPages = 1)
                if (!repository.hasMoreMerchantPages()) merchantsExhausted = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _error.value = "تعذر تحميل المزيد من المتاجر"
            } finally {
                loadingMoreMerchants = false
            }
        }
    }
    private var loadingMoreProducts = false
    private var productsExhausted = false
    fun loadMoreProducts() {
        if (loadingMoreProducts || productsExhausted) return
        loadingMoreProducts = true
        viewModelScope.launch {
            try {
                val more = repository.loadMoreProducts()
                if (!more && !repository.hasMoreProductPages()) productsExhausted = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _error.value = "تعذر تحميل المزيد من المنتجات"
            } finally {
                loadingMoreProducts = false
            }
        }
    }
    private var loadingMoreReels = false
    private var reelsExhausted = false
    fun loadMoreReels() {
        if (loadingMoreReels || reelsExhausted) return
        loadingMoreReels = true
        viewModelScope.launch {
            try {
                val more = repository.loadMoreReels()
                if (!more && !repository.hasMoreReelPages()) reelsExhausted = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _error.value = "تعذر تحميل المزيد من الريلز"
            } finally {
                loadingMoreReels = false
            }
        }
    }
    private val _reelsLoading = MutableStateFlow(true)
    val reelsLoading: StateFlow<Boolean> = _reelsLoading.asStateFlow()
    // Dead local-notification list removed: it had zero UI collectors
    // (real notifications live in NotificationViewModel). InAppNotification
    // data class below is kept — NotificationsScreen/AppNavigation use it
    // as their mapped UI model.
    val favoriteProductIds: StateFlow<Set<String>> = engagementRepository.favoriteProductIds
    val likedReelIds: StateFlow<Set<String>> = engagementRepository.likedReelIds
    val savedReelIds: StateFlow<Set<String>> = engagementRepository.savedReelIds
    @OptIn(ExperimentalCoroutinesApi::class)
    val favoriteProducts: StateFlow<List<ProductEntity>> = favoriteProductIds
        .map { it.take(500).toList() }
        .distinctUntilChanged()
        .flatMapLatest { ids ->
            if (ids.isEmpty()) flowOf(emptyList()) else repository.observeProductsByIds(ids)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    @OptIn(ExperimentalCoroutinesApi::class)
    val savedReels: StateFlow<List<ReelEntity>> = savedReelIds
        .map { it.take(500).toList() }
        .distinctUntilChanged()
        .flatMapLatest { ids ->
            if (ids.isEmpty()) flowOf(emptyList()) else repository.observeReelsByIds(ids)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val reelReactions: StateFlow<Map<String, String>> = engagementRepository.reelReactions
    // sortedReels/_reelCategoryMap/ReelsSortInput deleted: grep showed zero
    // readers; the reels feed is paged (pagedReels) in date order.
    // Single-flight owner for the one-time initial reels sync. The repository
    // methods (syncReelsFromServer etc.) are G-owned; the VM-side Mutex here
    // is what stops init + onSessionChanged racing into duplicate syncs.
    private val initialSyncMutex = kotlinx.coroutines.sync.Mutex()
    @Volatile private var initialSyncDone = false
    suspend fun ensureInitialSync() {
        initialSyncMutex.withLock {
            if (initialSyncDone) return
            try {
                // Room is the read cache. Only an empty cache causes one small
                // initial server page; revisiting the feed does not refetch reels.
                val localCount = kotlinx.coroutines.withTimeoutOrNull(1500L) {
                    repository.observeVisibleReelCount().first()
                } ?: 0
                val token = secureStorage.getString(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN, null)
                val online = com.example.core.util.ConnectivityUtil.isOnline(getApplication())
                if (localCount == 0 && online && !token.isNullOrBlank()) {
                    repository.syncReelsFromServer(maxPages = 1)
                }
                initialSyncDone = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                initialSyncDone = true
                _error.value = "تعذر تحميل الريلز، تحقق من الاتصال"
            } finally {
                _reelsLoading.value = false
            }
        }
    }
    init {
        viewModelScope.launch { ensureInitialSync() }
    }
    fun refreshReels() {
        _reelsLoading.value = true
        reelsExhausted = false
        viewModelScope.launch {
            try {
                repository.syncReelsFromServer(maxPages = 1)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _error.value = "تعذر تحديث الريلز، تحقق من الاتصال"
            } finally {
                _reelsLoading.value = false
            }
        }
    }
    val isPremium: StateFlow<Boolean> get() = paypal.isPremium
    val subscriptionPlan: StateFlow<String> get() = paypal.subscriptionPlan
    val subscriptionTier: StateFlow<com.example.domain.model.SubscriptionTier> get() = paypal.subscriptionTier
    fun initiatePayPalPayment(
        activity: android.app.Activity,
        planId: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) = paypal.initiatePayPalPayment(activity, planId, onSuccess, onError)
    fun checkSubscriptionStatus(onSuccess: (() -> Unit)? = null, onError: ((String) -> Unit)? = null) =
        paypal.checkSubscriptionStatus(onSuccess, onError)
    fun deepLinkCapturePayPal(orderId: String) = paypal.deepLinkCapturePayPal(orderId)
    fun cancelSubscription(onDone: ((Boolean) -> Unit)? = null) = paypal.cancelSubscription(onDone)
    val subscriptionPlans: StateFlow<List<com.example.data.ai.dto.SubscriptionPlan>> = paypal.plans
    fun loadSubscriptionPlans() = paypal.loadPlans()
    fun inspectAndGenerateAd(
        title: String,
        category: String,
        desc: String,
        onEvaluationResult: (Boolean, String, String) -> Unit
    ) = aiCoach.inspectAndGenerateAd(title, category, desc, onEvaluationResult)
    sealed interface PublishModerationDecision {
        data class Accepted(val generatedDescription: String) : PublishModerationDecision
        data class Rejected(val reason: String) : PublishModerationDecision
        data object OfflineSkipped : PublishModerationDecision
    }
    fun inspectContentForPublish(
        title: String,
        category: String,
        desc: String,
        onDecision: (PublishModerationDecision) -> Unit
    ) = aiCoach.inspectContentForPublish(title, category, desc, onDecision)
    private val viewsPrefsLock = Any()
    fun reportReelViewOncePerDay(reelId: String) {
        if (reelId.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val app = getApplication<Application>()
                val prefs = app.getSharedPreferences("ghassanstore_views", Context.MODE_PRIVATE)
                val key = "view_$reelId"
                val now = System.currentTimeMillis()
                // Prune stale dedupe entries (>24h would pass the check below
                // anyway) so the prefs file does not grow one key per reel
                // ever watched. Only the (non-suspending) prefs ops are locked.
                val alreadyReported = synchronized(viewsPrefsLock) {
                    val editor = prefs.edit()
                    var pruned = false
                    for ((k, v) in prefs.all) {
                        if (k.startsWith("view_") && v is Long && now - v > 24L * 60L * 60L * 1000L) {
                            editor.remove(k)
                            pruned = true
                        }
                    }
                    if (pruned) editor.apply()
                    now - prefs.getLong(key, 0L) < 24L * 60L * 60L * 1000L
                }
                if (alreadyReported) return@launch
                val ok = repository.reportReelView(reelId)
                if (ok) {
                    synchronized(viewsPrefsLock) {
                        prefs.edit().putLong(key, System.currentTimeMillis()).apply()
                    }
                }
            } catch (_: Exception) {}
        }
    }
    suspend fun fetchReelById(reelId: String): Boolean =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            try {
                val resp = aiApiService.getReelById(reelId)
                if (!resp.isSuccessful) return@withContext false
                val dto = resp.body() ?: return@withContext false
                repository.insertReel(
                    ReelEntity(
                        id = dto.id,
                        productId = dto.productId,
                        videoUri = dto.videoUri,
                        description = dto.description,
                        thumbnailUri = dto.thumbnailUri,
                        audioUri = dto.audioUri,
                        viewsCount = dto.viewsCount,
                        likesCount = dto.likesCount,
                        merchantId = dto.merchantId,
                        merchantName = dto.merchantName,
                        merchantAvatar = dto.merchantAvatar,
                        isVisible = dto.isVisible ?: true,
                        dateAdded = if (dto.dateAdded != 0L) dto.dateAdded else System.currentTimeMillis()
                    ).resolved()
                )
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
    fun observeReelById(reelId: String) = repository.observeReelById(reelId)
    fun observeProductById(productId: String) = repository.observeProductById(productId)
    suspend fun fetchProductById(productId: String): ProductEntity? =
        repository.fetchProductById(productId)
    fun toggleReelLike(reelId: String, productId: String?) { viewModelScope.launch {
            val isLikedNow = engagementRepository.toggleLikedReel(reelId)
            if (productId != null) {
                val category = repository.fetchProductById(productId)?.category
                if (category != null) {
                    engagementRepository.updateLikedCategory(category, if (isLikedNow) 1 else -1)
                }
            }
            repository.toggleReelLike(reelId, productId, isLikedNow)
        }
    }
    fun toggleFavoriteProduct(productId: String) {
        viewModelScope.launch { engagementRepository.toggleFavorite(productId) }
    }
    fun toggleSavedReel(reelId: String) {
        viewModelScope.launch { engagementRepository.toggleSavedReel(reelId) }
    }
    fun getCommentsForReel(reelId: String): Flow<List<CommentEntity>> {
        return repository.getCommentsForReel(reelId)
    }
    fun syncCommentsFromServer(reelId: String) {
        viewModelScope.launch { repository.syncCommentsFromServer(reelId) }
    }
    // Optimistic comment bubbles (ChatVM pattern): temp entities shown while
    // the real comment round-trips; removed on success (Room emits the real
    // row) or on failure (with the error toast).
    private val _pendingComments = MutableStateFlow<List<CommentEntity>>(emptyList())
    val pendingComments: StateFlow<List<CommentEntity>> = _pendingComments.asStateFlow()
    private var commentSendInFlight = false
    fun addCommentToReel(reelId: String, text: String, imageUri: android.net.Uri? = null, onComplete: () -> Unit = {}) {
        if (text.trim().isBlank() && imageUri == null) return
        // Single-flight: the sheet used to clear the text only in onComplete,
        // so a double-tap / IME-send + tap sent the same comment twice.
        if (commentSendInFlight) return
        commentSendInFlight = true
        // try/finally restructure: EVERY exit path (offline early-return
        // included — it previously leaked the flag and blocked all future
        // comments after one offline attempt) resets the guard.
        viewModelScope.launch {
            var tempId: String? = null
            try {
                if (!com.example.core.util.ConnectivityUtil.isOnline(getApplication())) {
                    android.widget.Toast.makeText(getApplication(), "لا يوجد اتصال — تعذر إرسال التعليق", android.widget.Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val me = currentUser.value
                val temp = CommentEntity(
                    id = "temp_${java.util.UUID.randomUUID()}",
                    reelId = reelId,
                    merchantId = me?.id ?: "",
                    merchantName = me?.name ?: "",
                    merchantAvatar = me?.avatarUri ?: "",
                    commentText = text.trim(),
                    imageUrl = "",
                    timestamp = System.currentTimeMillis()
                )
                tempId = temp.id
                _pendingComments.value = _pendingComments.value + temp
                val newlyCreated = repository.addComment(reelId, text.trim(), imageUri)
                if (imageUri != null && newlyCreated.imageUrl.isBlank()) {
                    android.widget.Toast.makeText(getApplication(), "تم إرسال النص بدون الصورة (تعذر رفعها)", android.widget.Toast.LENGTH_LONG).show()
                }
                onComplete()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("ShopVM", "addCommentToReel failed reel=$reelId", e)
                android.widget.Toast.makeText(getApplication(), "تعذر إرسال التعليق، حاول مجدداً", android.widget.Toast.LENGTH_SHORT).show()
            } finally {
                tempId?.let { tid ->
                    _pendingComments.value = _pendingComments.value.filterNot { it.id == tid }
                }
                commentSendInFlight = false
            }
        }
    }
    fun deleteCommentFromReel(commentId: String) {
        viewModelScope.launch {
            if (!repository.deleteComment(commentId)) {
                android.widget.Toast.makeText(getApplication(), "تعذر حذف التعليق، حاول مجدداً", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
}
data class InAppNotification(
    val id: String,
    val text: String,
    val type: String = "follow",
    val timestamp: Long = System.currentTimeMillis(),
    val isRead: Boolean = false,
    val metadata: Map<String, String> = emptyMap(),
    val actionRoute: String? = null
)
