package com.example.ui.viewmodel
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.domain.Result
import com.example.core.security.SecureStorage
import com.example.core.security.StorageKeys
import com.example.data.database.MerchantEntity
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
import com.example.data.repository.ShopRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import com.example.data.repository.parseCursorHeaders
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.example.ui.state.userErrorString
@HiltViewModel
class ProfileViewModel @Inject constructor(
    application: Application,
    // MerchantRepositoryInterface deleted by F: profile ops go through the
    // concrete ShopRepository delegations (MerchantStore/AuthStore).
    private val shopRepository: ShopRepository,
    private val secureStorage: SecureStorage,
    private val aiApiService: com.example.data.ai.remote.AiApiService,
    private val payPalRepository: com.example.data.ai.repository.PayPalRepositoryImpl
) : AndroidViewModel(application) {
    private val _currentProfile = MutableStateFlow<MerchantEntity?>(null)
    val currentProfile: StateFlow<MerchantEntity?> = _currentProfile.asStateFlow()
    private val _visitingProfile = MutableStateFlow<MerchantEntity?>(null)
    val visitingProfile: StateFlow<MerchantEntity?> = _visitingProfile.asStateFlow()
    private val _visitorFollowers = MutableStateFlow(0)
    val visitorFollowers: StateFlow<Int> = _visitorFollowers.asStateFlow()
    private val _visitingProducts = MutableStateFlow<List<ProductEntity>>(emptyList())
    val visitingProducts: StateFlow<List<ProductEntity>> = _visitingProducts.asStateFlow()
    private val _visitingReels = MutableStateFlow<List<ReelEntity>>(emptyList())
    val visitingReels: StateFlow<List<ReelEntity>> = _visitingReels.asStateFlow()
    private val _hasMoreVisitingProducts = MutableStateFlow(false)
    val hasMoreVisitingProducts: StateFlow<Boolean> = _hasMoreVisitingProducts.asStateFlow()
    private val _hasMoreVisitingReels = MutableStateFlow(false)
    val hasMoreVisitingReels: StateFlow<Boolean> = _hasMoreVisitingReels.asStateFlow()
    @Volatile private var activeVisitedMerchantId: String = ""
    @Volatile private var visitingProductCursor: String? = null
    @Volatile private var visitingReelCursor: String? = null
    @Volatile private var loadingMoreVisitingProducts = false
    @Volatile private var loadingMoreVisitingReels = false
    private var productMoreJob: Job? = null
    private var reelMoreJob: Job? = null
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()
    private val _isProfileLoading = MutableStateFlow(false)
    val isProfileLoading: StateFlow<Boolean> = _isProfileLoading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    // Premium single writer: ONLY the server subscription status fetched in
    // loadCurrentProfile writes _isPremium/_subscriptionPlan. (Two writers
    // raced before: a currentUser collector copying the session entity's
    // hasSubscription, and checkPremiumStatus inside loadCurrentProfile.)
    private val _isPremium = MutableStateFlow(false)
    val isPremium: StateFlow<Boolean> = _isPremium.asStateFlow()
    private val _subscriptionPlan = MutableStateFlow("")
    val subscriptionPlan: StateFlow<String> = _subscriptionPlan.asStateFlow()
    // Per-operation loading flags (load vs update vs conversation creation
    // used to share _isLoading and stomp each other's spinners).
    private val _isUpdatingProfile = MutableStateFlow(false)
    val isUpdatingProfile: StateFlow<Boolean> = _isUpdatingProfile.asStateFlow()
    private val _isCreatingConversation = MutableStateFlow(false)
    val isCreatingConversation: StateFlow<Boolean> = _isCreatingConversation.asStateFlow()
    val subscriptionTier: StateFlow<com.example.domain.model.SubscriptionTier> = combine(_isPremium, _subscriptionPlan) { premium, plan ->
        com.example.domain.model.SubscriptionManager.getTier(premium, plan)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.example.domain.model.SubscriptionTier.FREE)
    fun loadCurrentProfile(userId: String) {
        if (userId.isBlank()) return
        _isLoading.value = true
        viewModelScope.launch {
            try {
                val profile = shopRepository.getMerchantProfile(userId)
                if (profile != null) {
                    _currentProfile.value = profile
                } else {
                    _error.value = userErrorString(null as com.example.core.domain.AppError?)
                }
                try {
                    // Sole premium writer (server status only; the old
                    // checkPremiumStatus write raced this block).
                    val status = payPalRepository.getSubscriptionStatus()
                    if (status is Result.Success) {
                        _isPremium.value = status.data.active
                        _subscriptionPlan.value = status.data.planId
                    }
                } catch (_: Exception) { }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = userErrorString(e)
            } finally {
                _isLoading.value = false
            }
        }
    }
    private var followerJob: Job? = null
    private var productsJob: Job? = null
    private var reelsJob: Job? = null
    private var profileJob: Job? = null
    fun visitMerchantProfile(merchantId: String) {
        if (merchantId.isBlank()) {
            clearVisitingProfile()
            return
        }
        followerJob?.cancel()
        productsJob?.cancel()
        reelsJob?.cancel()
        profileJob?.cancel()
        productMoreJob?.cancel()
        reelMoreJob?.cancel()
        activeVisitedMerchantId = merchantId
        _visitingProfile.value = null
        _visitorFollowers.value = 0
        visitingProductCursor = null
        visitingReelCursor = null
        loadingMoreVisitingProducts = false
        loadingMoreVisitingReels = false
        _hasMoreVisitingProducts.value = false
        _hasMoreVisitingReels.value = false
        _visitingProducts.value = emptyList()
        _visitingReels.value = emptyList()
        _isProfileLoading.value = true
        profileJob = viewModelScope.launch {
            val profile = shopRepository.getMerchantProfile(merchantId)
            if (profile != null) {
                _visitingProfile.value = profile
            } else {
                _error.value = userErrorString(null as com.example.core.domain.AppError?)
            }
            _isProfileLoading.value = false
        }
        followerJob = viewModelScope.launch {
            shopRepository.getFollowerCount(merchantId).collect { count ->
                if (activeVisitedMerchantId == merchantId) _visitorFollowers.value = count
            }
        }
        productsJob = viewModelScope.launch {
            // Show locally cached merchant content immediately while the first
            // server page is in flight. Never load another seller's global feed.
            // Only reuse local product rows immediately for the signed-in owner's
            // own profile. Local product rows do not record moderation visibility,
            // so a cache hit for another merchant must not leak pending/unapproved items.
            val local = if (secureStorage.getString(SecureStorage.KEY_USER_ID, null) == merchantId) {
                try { shopRepository.getRecentProductsByMerchant(merchantId, 20).first() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { emptyList() }
            } else emptyList()
            if (activeVisitedMerchantId != merchantId) return@launch
            if (local.isNotEmpty()) _visitingProducts.value = local
            try {
                val resp = aiApiService.getProducts(page = null, limit = 20, merchantId = merchantId)
                if (resp.isSuccessful && activeVisitedMerchantId == merchantId) {
                    val dtos = resp.body().orEmpty()
                    val mapped = dtos.map { dto ->
                        ProductEntity(
                            id = dto.id, title = dto.title, description = dto.description,
                            category = dto.category, quantity = dto.quantity, price = dto.price,
                            currency = dto.currency, logoUri = dto.logoUri, imagesUris = dto.imagesUris,
                            reelsUri = "", merchantId = dto.merchantId, merchantName = dto.merchantName,
                            merchantPhone = "", likes = dto.likes, rating = dto.rating,
                            dateAdded = dto.dateAdded,
                            isVisible = dto.isVisible ?: false,
                            moderationStatus = dto.moderationStatus ?: "unknown"
                        ).resolved()
                    }
                    val (cursor, more) = parseCursorHeaders(resp.headers())
                    visitingProductCursor = cursor
                    _hasMoreVisitingProducts.value = more && !cursor.isNullOrBlank() && mapped.isNotEmpty()
                    _visitingProducts.value = mapped.distinctBy { it.id }
                } else if (resp.code() == 404 && activeVisitedMerchantId == merchantId) {
                    visitingProductCursor = null
                    _hasMoreVisitingProducts.value = false
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                if (activeVisitedMerchantId == merchantId) {
                    visitingProductCursor = null
                    _hasMoreVisitingProducts.value = false
                }
            }
        }
        reelsJob = viewModelScope.launch {
            val local = try { shopRepository.getRecentReelsByMerchant(merchantId, 20).first() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { emptyList() }
            if (activeVisitedMerchantId != merchantId) return@launch
            if (local.isNotEmpty()) _visitingReels.value = local
            try {
                val resp = aiApiService.getReels(page = null, limit = 20, merchantId = merchantId)
                if (resp.isSuccessful && activeVisitedMerchantId == merchantId) {
                    val dtos = resp.body().orEmpty()
                    val mapped = dtos.map { dto ->
                        ReelEntity(
                            id = dto.id, productId = dto.productId, videoUri = dto.videoUri,
                            description = dto.description, thumbnailUri = dto.thumbnailUri,
                            audioUri = dto.audioUri, viewsCount = dto.viewsCount,
                            likesCount = dto.likesCount, merchantId = dto.merchantId,
                            merchantName = dto.merchantName, merchantAvatar = dto.merchantAvatar,
                            isVisible = dto.isVisible ?: true,
                            dateAdded = dto.dateAdded.takeIf { it > 0L } ?: System.currentTimeMillis()
                        ).resolved()
                    }
                    val (cursor, more) = parseCursorHeaders(resp.headers())
                    visitingReelCursor = cursor
                    _hasMoreVisitingReels.value = more && !cursor.isNullOrBlank() && mapped.isNotEmpty()
                    _visitingReels.value = mapped.distinctBy { it.id }
                } else if (resp.code() == 404 && activeVisitedMerchantId == merchantId) {
                    visitingReelCursor = null
                    _hasMoreVisitingReels.value = false
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                if (activeVisitedMerchantId == merchantId) {
                    visitingReelCursor = null
                    _hasMoreVisitingReels.value = false
                }
            }
        }
    }

    fun loadMoreVisitingProducts() {
        val merchantId = activeVisitedMerchantId
        val cursor = visitingProductCursor
        if (merchantId.isBlank() || cursor.isNullOrBlank() ||
            !_hasMoreVisitingProducts.value || loadingMoreVisitingProducts) return
        loadingMoreVisitingProducts = true
        productMoreJob = viewModelScope.launch {
            try {
                val resp = aiApiService.getProducts(page = null, limit = 20, cursor = cursor, merchantId = merchantId)
                if (activeVisitedMerchantId != merchantId) return@launch
                if (resp.code() == 404) {
                    visitingProductCursor = null
                    _hasMoreVisitingProducts.value = false
                    return@launch
                }
                if (!resp.isSuccessful) return@launch
                val dtos = resp.body().orEmpty()
                val mapped = dtos.map { dto ->
                    ProductEntity(
                        id = dto.id, title = dto.title, description = dto.description,
                        category = dto.category, quantity = dto.quantity, price = dto.price,
                        currency = dto.currency, logoUri = dto.logoUri, imagesUris = dto.imagesUris,
                        reelsUri = "", merchantId = dto.merchantId, merchantName = dto.merchantName,
                        merchantPhone = "", likes = dto.likes, rating = dto.rating,
                        dateAdded = dto.dateAdded
                    ).resolved()
                }
                val (nextCursor, more) = parseCursorHeaders(resp.headers())
                _visitingProducts.value = (_visitingProducts.value + mapped).distinctBy { it.id }
                visitingProductCursor = nextCursor
                _hasMoreVisitingProducts.value = more && !nextCursor.isNullOrBlank() && mapped.isNotEmpty()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the cursor on transport failure so the next scroll can retry.
            } finally {
                loadingMoreVisitingProducts = false
            }
        }
    }

    fun loadMoreVisitingReels() {
        val merchantId = activeVisitedMerchantId
        val cursor = visitingReelCursor
        if (merchantId.isBlank() || cursor.isNullOrBlank() ||
            !_hasMoreVisitingReels.value || loadingMoreVisitingReels) return
        loadingMoreVisitingReels = true
        reelMoreJob = viewModelScope.launch {
            try {
                val resp = aiApiService.getReels(page = null, limit = 20, cursor = cursor, merchantId = merchantId)
                if (activeVisitedMerchantId != merchantId) return@launch
                if (resp.code() == 404) {
                    visitingReelCursor = null
                    _hasMoreVisitingReels.value = false
                    return@launch
                }
                if (!resp.isSuccessful) return@launch
                val dtos = resp.body().orEmpty()
                val mapped = dtos.map { dto ->
                    ReelEntity(
                        id = dto.id, productId = dto.productId, videoUri = dto.videoUri,
                        description = dto.description, thumbnailUri = dto.thumbnailUri,
                        audioUri = dto.audioUri, viewsCount = dto.viewsCount,
                        likesCount = dto.likesCount, merchantId = dto.merchantId,
                        merchantName = dto.merchantName, merchantAvatar = dto.merchantAvatar,
                        isVisible = dto.isVisible ?: true,
                        dateAdded = dto.dateAdded.takeIf { it > 0L } ?: System.currentTimeMillis()
                    ).resolved()
                }
                val (nextCursor, more) = parseCursorHeaders(resp.headers())
                _visitingReels.value = (_visitingReels.value + mapped).distinctBy { it.id }
                visitingReelCursor = nextCursor
                _hasMoreVisitingReels.value = more && !nextCursor.isNullOrBlank() && mapped.isNotEmpty()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the cursor on transport failure for a later scroll retry.
            } finally {
                loadingMoreVisitingReels = false
            }
        }
    }
    fun clearVisitingProfile() {
        followerJob?.cancel()
        productsJob?.cancel()
        reelsJob?.cancel()
        profileJob?.cancel()
        productMoreJob?.cancel()
        reelMoreJob?.cancel()
        activeVisitedMerchantId = ""
        visitingProductCursor = null
        visitingReelCursor = null
        loadingMoreVisitingProducts = false
        loadingMoreVisitingReels = false
        _hasMoreVisitingProducts.value = false
        _hasMoreVisitingReels.value = false
        _visitingProfile.value = null
        _visitingProducts.value = emptyList()
        _visitingReels.value = emptyList()
        _visitorFollowers.value = 0
    }
    override fun onCleared() {
        super.onCleared()
        followerJob?.cancel()
        productsJob?.cancel()
        reelsJob?.cancel()
        profileJob?.cancel()
        productMoreJob?.cancel()
        reelMoreJob?.cancel()
    }
    fun updateProfile(name: String, phone: String, avatar: String, cover: String, responseTime: String? = null, paymentInfo: String? = null, onDone: ((Boolean) -> Unit)? = null) {
        if (_isUpdatingProfile.value) return // single-flight: double-taps double-saved + double-popped
        _isUpdatingProfile.value = true
        viewModelScope.launch {
            var ok = false
            try {
                // ShopRepository.updateProfile uploads picked images then
                // delegates to AuthStore (Unit return; failures throw). The
                // session currentUser flow carries the updated entity.
                shopRepository.updateProfile(name, phone, avatar, cover, responseTime, paymentInfo)
                _currentProfile.value = shopRepository.currentUser.value
                ok = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = userErrorString(e)
            }
            _isUpdatingProfile.value = false
            onDone?.invoke(ok)
        }
    }
    private var createConversationJob: Job? = null
    private val pendingConversationCallbacks = mutableListOf<(String?) -> Unit>()
    fun createConversation(userId: String, otherUserName: String, otherUserAvatar: String, onComplete: (String?) -> Unit) {
        // Single-flight: concurrent taps share the in-flight request; every
        // queued callback receives the same result (no orphaned spinners,
        // no duplicate get-or-create round-trips).
        synchronized(pendingConversationCallbacks) {
            pendingConversationCallbacks.add(onComplete)
            if (createConversationJob?.isActive == true) return
        }
        _isCreatingConversation.value = true
        createConversationJob = viewModelScope.launch {
            var convId: String? = null
            try {
                convId = shopRepository.getOrCreateConversation(userId, otherUserName, otherUserAvatar)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = userErrorString(e)
            } finally {
                // Always reset the spinner and answer, or the caller's button
                // stays disabled forever after one failure.
                _isCreatingConversation.value = false
            }
            val callbacks: List<(String?) -> Unit>
            synchronized(pendingConversationCallbacks) {
                callbacks = pendingConversationCallbacks.toList()
                pendingConversationCallbacks.clear()
            }
            callbacks.forEach { it(convId) }
        }
    }
    fun clearError() { _error.value = null }
}
