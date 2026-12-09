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
import com.example.core.localization.AppLanguage
import com.example.data.ai.remote.AiApiService
import com.example.domain.usecase.ai.GetSalesCoachResponseUseCase
import com.example.domain.repository.PayPalRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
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
    payPalRepository: PayPalRepository,
    private val aiApiService: AiApiService,
) : AndroidViewModel(application) {
    private val _appLanguage = MutableStateFlow(AppLanguage.ARABIC)
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()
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
    // Lightweight snapshots are used for selectors/recommendation hints only.
    // The actual Home and Reels feeds use PagingSource and never retain the
    // entire growing table in a StateFlow.
    val allProducts: StateFlow<List<ProductEntity>> = repository.getRecentProducts(300)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val allReels: StateFlow<List<ReelEntity>> = repository.getRecentVisibleReels(300)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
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
        val current = _followingIds.value.toMutableSet()
        val isFollowing = current.contains(targetUserId)
        if (isFollowing) {
            current.remove(targetUserId)
        } else {
            current.add(targetUserId)
        }
        _followingIds.value = current
        viewModelScope.launch {
            repository.persistFollow(targetUserId, !isFollowing)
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
            try {
                repository.resetMerchantPagination()
                repository.syncMerchantsFromServer(maxPages = 1)
                if (!repository.hasMoreMerchantPages()) merchantsExhausted = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _error.value = "تعذر مزامنة المتاجر، تحقق من الاتصال"
            }
            try {
                repository.syncProductsFromServer(maxPages = 1)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _error.value = "تعذر مزامنة المنتجات، تحقق من الاتصال"
            }
            try {
                repository.syncReelsFromServer(maxPages = 1)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _error.value = "تعذر مزامنة الريلز، تحقق من الاتصال"
            }
        }
    }
    fun onSessionEnded() {
        syncedUserId = null
        merchantsExhausted = false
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
    private val _notifications = MutableStateFlow<List<InAppNotification>>(emptyList())
    val notifications: StateFlow<List<InAppNotification>> = _notifications.asStateFlow()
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
    private val likedCategories: StateFlow<Map<String, Int>> = engagementRepository.likedCategories
    val reelReactions: StateFlow<Map<String, String>> = engagementRepository.reelReactions
    private val _reelCategoryMap = MutableStateFlow<Map<String, String>>(emptyMap())
    private data class ReelsSortInput(
        val reels: List<ReelEntity>,
        val products: List<ProductEntity>,
        val likedCats: Map<String, Int>,
        val catMap: Map<String, String>
    )
    val sortedReels: StateFlow<List<ReelEntity>> = combine(
        allReels, allProducts, engagementRepository.likedCategories, _reelCategoryMap
    ) { reels, products, likedCats, catMap ->
        ReelsSortInput(reels, products, likedCats, catMap)
    }.map { input ->
        if (input.reels.isEmpty()) return@map input.reels
        val categoryByReel = input.catMap.ifEmpty {
            input.products.associate { p -> p.id to p.category }
        }
        val now = System.currentTimeMillis()
        val source = input.reels.take(50)
        val ranked = source.map { reel ->
            val category = categoryByReel[reel.productId] ?: ""
            val catBoost = input.likedCats[category] ?: 0
            val freshness = 1.0 - ((now - reel.dateAdded) / 86400000.0 / 30.0).coerceIn(0.0, 1.0)
            val popularity = (reel.likesCount * 3 + reel.viewsCount).toDouble() / 1000.0
            val score = (catBoost * 10.0) + (popularity * 2.0) + (freshness * 5.0)
            reel to score
        }.sortedByDescending { it.second }.map { it.first }
        val priority = ranked.take(200).toMutableList()
        val fresh = ranked.drop(200).filter { now - it.dateAdded < 86400000L }.take(20)
        if (fresh.isNotEmpty()) {
            // FIX #9b: the old loop called priority.add(0, reel) N times — O(N²)
            // because each insertion shifts every existing element by one slot.
            // A single addAll(0, list) is one O(N) copy instead.
            priority.addAll(0, fresh.reversed())
        }
        val priorityIds = priority.mapTo(HashSet(priority.size)) { it.id }
        val remainder = ranked.filterNot { it.id in priorityIds }
        val uncappedTail = input.reels.drop(source.size).filterNot { it.id in priorityIds }
        priority + remainder + uncappedTail
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), emptyList())
    init {
        val langCode = secureStorage.getString(StorageKeys.LANG_CODE, AppLanguage.ARABIC.code)
        val matchedLang = AppLanguage.entries.find { it.code == langCode } ?: AppLanguage.ARABIC
        _appLanguage.value = matchedLang
        viewModelScope.launch {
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
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _error.value = "تعذر تحميل الريلز، تحقق من الاتصال"
            }
            _reelsLoading.value = false
        }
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
        context: Context,
        planId: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) = paypal.initiatePayPalPayment(context, planId, onSuccess, onError)
    fun checkSubscriptionStatus(onSuccess: (() -> Unit)? = null) =
        paypal.checkSubscriptionStatus(onSuccess)
    fun deepLinkCapturePayPal(orderId: String) = paypal.deepLinkCapturePayPal(orderId)
    fun cancelSubscription(onDone: ((Boolean) -> Unit)? = null) = paypal.cancelSubscription(onDone)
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
    fun reportReelViewOncePerDay(reelId: String) {
        if (reelId.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val app = getApplication<Application>()
                val prefs = app.getSharedPreferences("ghassanstore_views", Context.MODE_PRIVATE)
                val key = "view_$reelId"
                val last = prefs.getLong(key, 0L)
                if (System.currentTimeMillis() - last < 24L * 60L * 60L * 1000L) return@launch
                val ok = repository.reportReelView(reelId)
                if (ok) prefs.edit().putLong(key, System.currentTimeMillis()).apply()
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
    fun toggleReelLike(reelId: String, productId: String?) { viewModelScope.launch {
            val isLikedNow = engagementRepository.toggleLikedReel(reelId)
            if (productId != null) {
                val category = repository.fetchProductById(productId)?.category
                if (category != null) {
                    engagementRepository.updateLikedCategory(category, if (isLikedNow) 1 else -1)
                }
            }
            repository.toggleReelLike(reelId, productId, isLikedNow)
            if (isLikedNow) {
                val matchedReel = repository.getReelById(reelId)
                val textMsg = if (matchedReel != null) {
                    "لقد حظي المنتج ${matchedReel.description.take(15)} بإعجاب جديد"
                } else {
                    "لقد تلقى مقطع الريلز الخاص بك إعجاباً جديداً"
                }
                addNotification(textMsg)
            }
        }
    }
    fun toggleFavoriteProduct(productId: String) {
        viewModelScope.launch { engagementRepository.toggleFavorite(productId) }
    }
    fun toggleSavedReel(reelId: String) {
        viewModelScope.launch { engagementRepository.toggleSavedReel(reelId) }
    }
    private fun addNotification(text: String, type: String? = null) {
        val inferred = type ?: when {
            text.contains("إعجاب") || text.contains("أعجب") -> "like"
            text.contains("تعليق") -> "comment"
            text.contains("شراء") || text.contains("طلب") -> "order"
            text.contains("تابع") -> "follow"
            text.contains("رسالة") || text.contains("مرفق") -> "message"
            else -> "follow"
        }
        val nextNotif = InAppNotification(
            id = java.util.UUID.randomUUID().toString(),
            text = text,
            type = inferred
        )
        _notifications.value = listOf(nextNotif) + _notifications.value
    }
    fun deleteNotification(id: String) {
        _notifications.value = _notifications.value.filterNot { it.id == id }
    }
    fun markAllNotificationsAsRead() {
        val updated = _notifications.value.map { it.copy(isRead = true) }
        _notifications.value = updated
    }
    fun getCommentsForReel(reelId: String): Flow<List<CommentEntity>> {
        return repository.getCommentsForReel(reelId)
    }
    fun syncCommentsFromServer(reelId: String) {
        viewModelScope.launch { repository.syncCommentsFromServer(reelId) }
    }
    private var commentSendInFlight = false
    fun addCommentToReel(reelId: String, text: String, imageUri: android.net.Uri? = null, onComplete: () -> Unit = {}) {
        if (text.trim().isBlank() && imageUri == null) return
        // Single-flight: the sheet used to clear the text only in onComplete,
        // so a double-tap / IME-send + tap sent the same comment twice.
        if (commentSendInFlight) return
        commentSendInFlight = true
        if (!com.example.core.util.ConnectivityUtil.isOnline(getApplication())) {
            android.widget.Toast.makeText(getApplication(), "لا يوجد اتصال — تعذر إرسال التعليق", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        viewModelScope.launch {
            try {
                val newlyCreated = repository.addComment(reelId, text.trim(), imageUri)
                if (imageUri != null && newlyCreated.imageUrl.isBlank()) {
                    android.widget.Toast.makeText(getApplication(), "تم إرسال النص بدون الصورة (تعذر رفعها)", android.widget.Toast.LENGTH_LONG).show()
                }
                addNotification("تعليق جديد: ${newlyCreated.commentText.take(15)} من ${newlyCreated.merchantName}")
                onComplete()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("ShopVM", "addCommentToReel failed reel=$reelId", e)
                android.widget.Toast.makeText(getApplication(), "تعذر إرسال التعليق، حاول مجدداً", android.widget.Toast.LENGTH_SHORT).show()
            } finally {
                commentSendInFlight = false
            }
        }
    }
    fun deleteCommentFromReel(commentId: String) {
        viewModelScope.launch {
            repository.deleteComment(commentId)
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
