package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import android.content.Intent
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.example.core.security.StorageKeys
import com.example.data.database.ChatHistoryEntity
import com.example.data.database.MerchantEntity
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
import com.example.data.database.CommentEntity
import com.example.data.repository.DraftRepository
import com.example.data.repository.EngagementRepository
import com.example.data.repository.ShopRepository
import com.example.core.domain.Result
import com.example.core.localization.AppLanguage
import com.example.data.ai.remote.AiApiService
import com.example.data.ai.remote.AuthApiService
import com.example.data.groq.GroqService
import com.example.domain.usecase.ai.GetSalesCoachResponseUseCase
import com.example.domain.repository.PayPalRepository
import com.example.ui.state.DraftState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job

/**
 * Represents the state of an in-progress reel upload/processing.
 * Shown as a Facebook-style stories upload indicator on ExploreScreen.
 */
data class ReelUploadState(
    val reelId: String,
    val progress: Float, // 0.0 - 1.0
    val isDone: Boolean = false,
    val hasFailed: Boolean = false
)

@HiltViewModel
class ShopViewModel @Inject constructor(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
    val repository: ShopRepository,
    private val secureStorage: com.example.core.security.SecureStorage,
    private val engagementRepository: EngagementRepository,
    private val draftRepository: DraftRepository,
    private val getSalesCoachResponse: GetSalesCoachResponseUseCase,
    private val payPalRepository: PayPalRepository,
    private val aiApiService: AiApiService,
    private val authApiService: AuthApiService,
    private val groqService: GroqService
) : AndroidViewModel(application) {

    // Languages and Theme configuration

    private val _appLanguage = MutableStateFlow(AppLanguage.ARABIC)
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()

    private val _isDarkTheme = MutableStateFlow(true) // Default to elegant dark theme
    val isDarkTheme: StateFlow<Boolean> = _isDarkTheme.asStateFlow()

    // Navigation and UX Flow
    private val _currentScreen = MutableStateFlow("home")
    val currentScreen: StateFlow<String> = _currentScreen.asStateFlow()

    private val _statsActiveTab = MutableStateFlow(0) // State for Statistics Screen (0=Stats, 1=Smart Chat Advisor)
    val statsActiveTab: StateFlow<Int> = _statsActiveTab.asStateFlow()

    fun setStatsActiveTab(tabIndex: Int) {
        _statsActiveTab.value = tabIndex
    }

    // Authentication State
    val currentUser: StateFlow<MerchantEntity?> = repository.currentUser

    // Fetches fresh account details (name, email, login method) from the backend.
    suspend fun fetchCurrentAccount(): com.example.data.ai.remote.UserDto? = repository.fetchMe()

    // Main Flows
    val allProducts: StateFlow<List<ProductEntity>> = repository.getAllProducts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allReels: StateFlow<List<ReelEntity>> = repository.getAllReels()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val chatMessages: StateFlow<List<ChatHistoryEntity>> = repository.getChatHistory()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // ── Merchants (At-Tujjar) ─────────────────────────────────────
    val allMerchants: StateFlow<List<MerchantEntity>> = repository.getAllMerchants()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // ── Reel Upload Progress (Facebook stories-style indicator) ───
    // P0 FIX: real upload StateFlow driven by OkHttp CountingRequestBody
    // (replaces fake 0.2/0.5/0.8 stages). Compress progress from FFmpeg stays separate.
    // ViewModel-scoped (NOT composable remember) so rotation + process
    // recreation via SavedStateHandle keep progress visible. For WorkManager
    // uploads, observe getWorkInfoByIdLiveData(uploadWorkId) in the UI.
    private val _reelUploadState = MutableStateFlow<ReelUploadState?>(null)
    val reelUploadState: StateFlow<ReelUploadState?> = _reelUploadState.asStateFlow()

    // P1 rotation survival: draft video URI lives in SavedStateHandle (uri string),
    // not composable remember — survives rotation + process death.
    val draftVideoUri: StateFlow<String?> =
        savedStateHandle.getStateFlow("draft_video_uri", null)
    fun setDraftVideoUri(uriString: String?) {
        savedStateHandle["draft_video_uri"] = uriString
    }

    // P1: WorkManager upload id so ReelEditorScreen can observe
    // getWorkInfoByIdLiveData across rotation.
    private val _uploadWorkId = MutableStateFlow<java.util.UUID?>(null)
    val uploadWorkId: StateFlow<java.util.UUID?> = _uploadWorkId.asStateFlow()
    fun setUploadWorkId(id: java.util.UUID?) { _uploadWorkId.value = id }

    private val _reelUploadProgress = MutableStateFlow(0f)
    val reelUploadProgress: StateFlow<Float> = _reelUploadProgress.asStateFlow()

    fun startReelUpload(reelId: String) {
        _reelUploadProgress.value = 0.05f
        _reelUploadState.value = ReelUploadState(reelId = reelId, progress = 0.1f)
    }

    fun updateReelUploadProgress(reelId: String, progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        _reelUploadProgress.value = p
        _reelUploadState.value = ReelUploadState(reelId = reelId, progress = p)
    }

    fun finishReelUpload() {
        _reelUploadProgress.value = 1f
        _reelUploadState.value = _reelUploadState.value?.copy(progress = 1f, isDone = true)
        viewModelScope.launch {
            kotlinx.coroutines.delay(2000)
            _reelUploadState.value = null
            _reelUploadProgress.value = 0f
        }
    }

    fun failReelUpload() {
        _reelUploadState.value = _reelUploadState.value?.copy(hasFailed = true)
        viewModelScope.launch {
            kotlinx.coroutines.delay(3000)
            _reelUploadState.value = null
            _reelUploadProgress.value = 0f
        }
    }

    private val _followingIds = MutableStateFlow<Set<String>>(emptySet())
    val followingIds: StateFlow<Set<String>> = _followingIds.asStateFlow()

    fun toggleFollow(targetUserId: String) {
        val current = _followingIds.value.toMutableSet()
        val isFollowing = current.contains(targetUserId)
        
        // Optimistic UI update
        if (isFollowing) {
            current.remove(targetUserId)
        } else {
            current.add(targetUserId)
        }
        _followingIds.value = current

        // Persist locally + backend sync via repository (single source, correct key "following_id")
        viewModelScope.launch {
            repository.persistFollow(targetUserId, !isFollowing)
        }
    }

    // ── Messages ──────────────────────────────────────────────────
    private val _messages = MutableStateFlow<List<com.example.data.ai.dto.MessageConversationDto>>(emptyList())
    val messages: StateFlow<List<com.example.data.ai.dto.MessageConversationDto>> = _messages.asStateFlow()

    init {
        // Sync products & reels from backend server on startup.
        // Independent fetches run concurrently (were sequential in one job).
        viewModelScope.launch { repository.syncProductsFromServer() }
        viewModelScope.launch { repository.syncReelsFromServer() }
        // Load followed merchants from local DB
        viewModelScope.launch {
            repository.getFollowingIds().collect { ids ->
                _followingIds.value = ids
            }
        }
    }

    private val _viewingMerchant = MutableStateFlow<MerchantEntity?>(null)
    val viewingMerchant: StateFlow<MerchantEntity?> = _viewingMerchant.asStateFlow()

    private val _viewingMerchantProducts = MutableStateFlow<List<ProductEntity>>(emptyList())
    val viewingMerchantProducts: StateFlow<List<ProductEntity>> = _viewingMerchantProducts.asStateFlow()

    private val _viewingMerchantReels = MutableStateFlow<List<ReelEntity>>(emptyList())
    val viewingMerchantReels: StateFlow<List<ReelEntity>> = _viewingMerchantReels.asStateFlow()

    // AI Moderation & Auto Descriptor State
    private val _moderationLoading = MutableStateFlow(false)
    val moderationLoading: StateFlow<Boolean> = _moderationLoading.asStateFlow()

    private val _moderationViolation = MutableStateFlow<String?>(null)
    val moderationViolation: StateFlow<String?> = _moderationViolation.asStateFlow()

    private val _moderationSuccessDesc = MutableStateFlow<String?>(null)
    val moderationSuccessDesc: StateFlow<String?> = _moderationSuccessDesc.asStateFlow()

    // Pricing Suggestion State
    private val _suggestedPriceState = MutableStateFlow<String?>(null)
    val suggestedPriceState: StateFlow<String?> = _suggestedPriceState.asStateFlow()

    private val _isPricingLoading = MutableStateFlow(false)
    val isPricingLoading: StateFlow<Boolean> = _isPricingLoading.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    // Loading states for skeleton screens
    private val _isLoadingInitial = MutableStateFlow(true)
    val isLoadingInitial: StateFlow<Boolean> = _isLoadingInitial.asStateFlow()

    // Subscription & Premium State — persisted via StorageKeys (single source)
    // Premium access is granted only after a successful server status read.
    // SecureStorage is merely a cache and can never authorize premium behavior.
    private val _isPremium = MutableStateFlow(false)
    val isPremium: StateFlow<Boolean> = _isPremium.asStateFlow()

    private val _subscriptionPlan = MutableStateFlow(
        secureStorage.getString(StorageKeys.SUBSCRIPTION_PLAN, "") ?: ""
    )
    val subscriptionPlan: StateFlow<String> = _subscriptionPlan.asStateFlow()

    // Subscription tier derived from plan
    val subscriptionTier: StateFlow<com.example.domain.model.SubscriptionTier> = combine(_isPremium, _subscriptionPlan) { premium, plan ->
        com.example.domain.model.SubscriptionManager.getTier(premium, plan)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.example.domain.model.SubscriptionTier.FREE)

    /**
     * Starts a real server-side PayPal order. Premium is not activated locally.
     */
    fun initiatePayPalPayment(
        context: Context,
        planId: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        viewModelScope.launch {
            when (val result = payPalRepository.createOrder(planId)) {
                is Result.Success -> {
                    _pendingPayPalOrderId = result.data.orderId
                    _pendingPlanId = planId
                    secureStorage.putString(StorageKeys.PENDING_PAYPAL_ORDER_ID, _pendingPayPalOrderId)
                    secureStorage.putString(StorageKeys.PENDING_PAYPAL_PLAN_ID, _pendingPlanId)
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(result.data.approvalUrl)))
                        onSuccess()
                    } catch (_: Exception) {
                        onError("تعذر فتح صفحة PayPal")
                    }
                }
                is Result.Error -> onError("تعذر إنشاء طلب PayPal")
                is Result.Loading -> {}
            }
        }
    }

    private var _pendingPayPalOrderId: String =
        secureStorage.getString(StorageKeys.PENDING_PAYPAL_ORDER_ID, "") ?: ""
    private var _pendingPlanId: String =
        secureStorage.getString(StorageKeys.PENDING_PAYPAL_PLAN_ID, "") ?: ""

    fun capturePayPalOrder(onSuccess: () -> Unit, onError: (String) -> Unit) {
        val orderId = _pendingPayPalOrderId
        if (orderId.isBlank()) { onError("لا يوجد طلب دفع معلق"); return }
        viewModelScope.launch {
            when (val result = payPalRepository.captureOrder(orderId)) {
                is Result.Success -> {
                    _pendingPayPalOrderId = ""
                    _pendingPlanId = ""
                    secureStorage.putString(StorageKeys.PENDING_PAYPAL_ORDER_ID, "")
                    secureStorage.putString(StorageKeys.PENDING_PAYPAL_PLAN_ID, "")
                    checkSubscriptionStatus(onSuccess)
                }
                is Result.Error -> onError("تعذر تأكيد الدفع")
                is Result.Loading -> {}
            }
        }
    }

    fun checkSubscriptionStatus(onSuccess: (() -> Unit)? = null) {
        viewModelScope.launch {
            when (val result = payPalRepository.getSubscriptionStatus()) {
                is Result.Success -> {
                    val sub = result.data
                    _isPremium.value = sub.active
                    _subscriptionPlan.value = sub.planId
                    secureStorage.putBoolean(StorageKeys.IS_PREMIUM, sub.active)
                    secureStorage.putString(StorageKeys.SUBSCRIPTION_PLAN, sub.planId)
                    if (sub.active) secureStorage.putLong(StorageKeys.PREMIUM_SINCE, System.currentTimeMillis())
                    onSuccess?.invoke()
                }
                is Result.Error -> onSuccess?.invoke()
                is Result.Loading -> {}
            }
        }
    }

    fun deepLinkCapturePayPal(orderId: String) {
        if (orderId.isBlank()) return
        _pendingPayPalOrderId = orderId
        secureStorage.putString(StorageKeys.PENDING_PAYPAL_ORDER_ID, orderId)
        capturePayPalOrder({}, {})
    }

    fun resetPendingPayPalOrder() {
        _pendingPayPalOrderId = ""
        _pendingPlanId = ""
        secureStorage.putString(StorageKeys.PENDING_PAYPAL_ORDER_ID, "")
        secureStorage.putString(StorageKeys.PENDING_PAYPAL_PLAN_ID, "")
    }

    fun handlePaymentCallback(uri: android.net.Uri?) {
        val orderId = uri?.getQueryParameter("token") ?: uri?.getQueryParameter("orderId")
        if (!orderId.isNullOrBlank()) deepLinkCapturePayPal(orderId)
    }

    @Deprecated("Premium state is server authoritative")
    fun activatePremium(@Suppress("UNUSED_PARAMETER") planId: String) {
        // Compatibility shim for old callers: never mutate premium locally.
        checkSubscriptionStatus()
    }

    fun cancelSubscription() {
        viewModelScope.launch {
            when (val result = payPalRepository.cancelSubscription()) {
                is Result.Success -> checkSubscriptionStatus()
                is Result.Error -> { /* Preserve server-derived state when cancellation fails. */ }
                is Result.Loading -> {}
            }
        }
    }

    // Groq AI Chat State
    private val _aiChatMessages = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val aiChatMessages: StateFlow<List<Pair<String, String>>> = _aiChatMessages.asStateFlow()

    private val _aiChatLoading = MutableStateFlow(false)
    val aiChatLoading: StateFlow<Boolean> = _aiChatLoading.asStateFlow()

    fun sendAiMessage(userMessage: String) {
        if (_aiChatLoading.value) return
        viewModelScope.launch {
            val currentHistory = _aiChatMessages.value.toMutableList()
            currentHistory.add("user" to userMessage)
            _aiChatMessages.value = currentHistory
            _aiChatLoading.value = true

            val allProds = allProducts.value
            val allRls = allReels.value
            val user = currentUser.value
            // BIA ghir dyal had compte: filter b merchantId dyal logged-in user
            // bach matkonch lakhbata m3a accounts khrin. Ila ma kaynch user,
            // context khawi (model mayjawbch 3la store).
            val myId = user?.id.orEmpty()
            val products = if (myId.isBlank()) emptyList() else allProds.filter { it.merchantId == myId }
            val reels = if (myId.isBlank()) emptyList() else allRls.filter { it.merchantId == myId }
            // STRONG store env: counts + top product names/descriptions/prices
            // bach Groq ychof lmatjar bessa7 (asmi2a, atmina, categories),
            // machi ghir ar9am. Ila ma kayfhmch tsawr/video, kaykhdem b kitaba.
            val storeContext = buildString {
                append("معلومات المتجر: ${products.size} منتج نشط، ${reels.size} ريلز. ")
                append("التاجر: ${user?.name ?: "غير معروف"}. ")
                if (products.isNotEmpty()) {
                    append("المنتجات: ")
                    products.take(10).forEachIndexed { i, p ->
                        append("${i + 1}) ${p.title} (${p.category}, ${p.price} ${p.currency}) - ${p.description.take(80)}؛ ")
                    }
                }
            }.take(1000)

            val result = groqService.sendMessage(
                userMessage = userMessage,
                chatHistory = currentHistory.dropLast(1),
                storeContext = storeContext
            )

            _aiChatLoading.value = false

            result.onSuccess { reply ->
                val updatedHistory = _aiChatMessages.value.toMutableList()
                updatedHistory.add("assistant" to reply)
                _aiChatMessages.value = updatedHistory
            }.onFailure { err ->
                val updatedHistory = _aiChatMessages.value.toMutableList()
                updatedHistory.add("assistant" to "عذراً، حدث خطأ: ${err.message}")
                _aiChatMessages.value = updatedHistory
            }
        }
    }

    fun clearAiChat() {
        _aiChatMessages.value = emptyList()
    }

    // PDF and CSV Generators
    fun generateStatsCsv(context: android.content.Context, products: List<ProductEntity>, reels: List<ReelEntity>, onSuccess: (String) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                if (!downloadsDir.exists()) downloadsDir.mkdirs()
                
                val file = java.io.File(downloadsDir, "Ghassanstore_Stats_${System.currentTimeMillis()}.csv")
                file.bufferedWriter().use { out ->
                    out.write("Type,Title,Views,Likes,Price\n")
                    products.forEach {
                        out.write("Product,${it.title.replace(",", " ")},0,0,${it.price}\n")
                    }
                    reels.forEach {
                        out.write("Reel,${it.description.replace(",", " ")},${it.viewsCount},0,0\n")
                    }
                }
                
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    onSuccess(file.absolutePath)
                }
            } catch (e: Exception) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    onError(e.message ?: "Error exporting CSV")
                }
            }
        }
    }

    fun generateStatsPdf(context: android.content.Context, products: List<ProductEntity>, reels: List<ReelEntity>, onSuccess: (String) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val pdfDocument = android.graphics.pdf.PdfDocument()
                val pageInfo = android.graphics.pdf.PdfDocument.PageInfo.Builder(595, 842, 1).create() // A4
                val page = pdfDocument.startPage(pageInfo)
                val canvas = page.canvas
                val paint = android.graphics.Paint().apply {
                    color = android.graphics.Color.BLACK
                    textSize = 16f
                }
                
                var yPosition = 50f
                canvas.drawText("Ghassanstore Statistics Report", 50f, yPosition, paint)
                yPosition += 40f
                paint.textSize = 12f
                
                canvas.drawText("Products: ${products.size}", 50f, yPosition, paint)
                yPosition += 20f
                canvas.drawText("Reels: ${reels.size}", 50f, yPosition, paint)
                
                pdfDocument.finishPage(page)
                
                val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                if (!downloadsDir.exists()) downloadsDir.mkdirs()
                val file = java.io.File(downloadsDir, "Ghassanstore_Stats_${System.currentTimeMillis()}.pdf")
                
                file.outputStream().use {
                    pdfDocument.writeTo(it)
                }
                pdfDocument.close()
                
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    onSuccess(file.absolutePath)
                }
            } catch (e: Exception) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    onError(e.message ?: "Error exporting PDF")
                }
            }
        }
    }
    private val _reelsLoading = MutableStateFlow(true)
    val reelsLoading: StateFlow<Boolean> = _reelsLoading.asStateFlow()

    private val _profileLoading = MutableStateFlow(false)
    val profileLoading: StateFlow<Boolean> = _profileLoading.asStateFlow()

    // In-app notifications
    private val _notifications = MutableStateFlow<List<InAppNotification>>(emptyList())
    val notifications: StateFlow<List<InAppNotification>> = _notifications.asStateFlow()

    // Draft states — SINGLE source via DraftRepository (fix duplicate draft bug)
    val draftState: StateFlow<DraftState> = draftRepository.draftState

    // Favorites — SINGLE source via EngagementRepository
    val favoriteProductIds: StateFlow<Set<String>> = engagementRepository.favoriteProductIds
    private val _showOnlyFavorites = MutableStateFlow(false)
    val showOnlyFavorites: StateFlow<Boolean> = _showOnlyFavorites.asStateFlow()
    fun toggleShowOnlyFavorites() { _showOnlyFavorites.value = !_showOnlyFavorites.value }
    fun setShowOnlyFavorites(show: Boolean) { _showOnlyFavorites.value = show }

    // Search history — SINGLE source
    val searchHistory: StateFlow<List<String>> = engagementRepository.searchHistory

    // Liked reels — SINGLE source
    val likedReelIds: StateFlow<Set<String>> = engagementRepository.likedReelIds

    // Liked categories & reactions — SINGLE source
    val likedCategories: StateFlow<Map<String, Int>> = engagementRepository.likedCategories
    val reelReactions: StateFlow<Map<String, String>> = engagementRepository.reelReactions

    // Reel → category lookup cache (derived from linked products)
    private val _reelCategoryMap = MutableStateFlow<Map<String, String>>(emptyMap())

    // Sorted reels — senior 50k fix: limit + background thread to avoid OOM/UI freeze
    val sortedReels: StateFlow<List<ReelEntity>> = combine(
        allReels, allProducts, engagementRepository.likedCategories, _reelCategoryMap
    ) { reels, products, likedCats, catMap ->
        if (reels.isEmpty()) return@combine reels
        // لـ 50k reels: نُقلل لـ 500 فقط بعد الفرز لتجنب 20MB list في RAM و freeze
        withContext(Dispatchers.Default) {
            val categoryByReel = catMap.ifEmpty {
                products.associate { p -> p.id to p.category }
            }
            val now = System.currentTimeMillis()
            // take 1000 قبل الفرز إذا كبير جداً لتقليل CPU
            val source = if (reels.size > 2000) reels.take(2000) else reels
            source.map { reel ->
                val category = categoryByReel[reel.productId] ?: ""
                val catBoost = likedCats[category] ?: 0
                val freshness = 1.0 - ((now - reel.dateAdded) / 86400000.0 / 30.0).coerceIn(0.0, 1.0)
                val popularity = (reel.likesCount * 3 + reel.viewsCount).toDouble() / 1000.0
                val score = (catBoost * 10.0) + (popularity * 2.0) + (freshness * 5.0)
                reel to score
            }.sortedByDescending { it.second }.take(500).map { it.first }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), emptyList())

    init {
        // Load settings preference via StorageKeys
        val langCode = secureStorage.getString(StorageKeys.LANG_CODE, AppLanguage.ARABIC.code)
        val matchedLang = AppLanguage.values().find { it.code == langCode } ?: AppLanguage.ARABIC
        _appLanguage.value = matchedLang

        val dark = secureStorage.getBoolean(StorageKeys.IS_DARK_THEME, true)
        _isDarkTheme.value = dark

        // Build reel→category map for recommendation algorithm
        viewModelScope.launch {
            allProducts.collect { products ->
                _reelCategoryMap.value = products.associate { p -> p.id to p.category }
            }
        }

        // Load reels and mark loading as done when data arrives
        // P0 FIX: `first{isNotEmpty()}` hung forever on empty DB (leaked collector).
        // Use timeout + firstOrNull so empty installs still resolve.
        viewModelScope.launch {
            try {
                kotlinx.coroutines.withTimeout(2000) {
                    allReels.firstOrNull { it.isNotEmpty() }
                }
            } catch (_: Exception) { /* timeout → fall through to fallback below */ }
            _reelsLoading.value = false
        }
        // Fallback: if no reels exist, stop loading after a short delay
        viewModelScope.launch {
            kotlinx.coroutines.delay(500)
            if (_reelsLoading.value) _reelsLoading.value = false
        }
    }

    // Switch Language — via StorageKeys
    // DEPRECATED single-source: AuthViewModel is the canonical owner of lang/theme.
    // Hado b9aw ghir for backward-compat (Explore fallback). Jdad: use AuthViewModel.setLanguage.
    // Kayktbo l nafs keys, walakin in-memory dyal AuthViewModel ma kayt-updateach —
    // dakchi 3lach ExploreScreen daba katakhod lang mn AppNavigation (AuthViewModel).
    @Deprecated("Use AuthViewModel.setLanguage — single source for lang to keep screens independent")
    fun setLanguage(language: AppLanguage) {
        _appLanguage.value = language
        secureStorage.putString(StorageKeys.LANG_CODE, language.code)
    }

    // Switch Theme — via StorageKeys
    @Deprecated("Use AuthViewModel.toggleDarkTheme — single source for theme")
    fun setDarkTheme(enabled: Boolean) {
        _isDarkTheme.value = enabled
        secureStorage.putBoolean(StorageKeys.IS_DARK_THEME, enabled)
    }

    // Screen Nav
    fun navigateTo(screen: String) {
        _currentScreen.value = screen
    }

    // Logout — SINGLE source is AuthViewModel.logout() (clears loginResult).
    // This stays only for legacy callers (Settings). Must be SYNCHRONOUS:
    // wrapping repository.logout() in viewModelScope.launch delayed
    // _currentUser=null by one frame, so the nav-guard saw stale user
    // and skipped the redirect to Login. repository.logout() itself is
    // already sync for local wipe (network revoke is fire-and-forget inside).
    fun logout() {
        repository.logout()
    }

    fun isValidEmail(email: String): Boolean = repository.isValidEmail(email)

    // TODO: Remove duplicated auth functions below after ShopViewModel split.
    // These duplicate AuthViewModel's auth logic and should be consolidated.

    suspend fun checkEmailExists(email: String): Boolean {
        return repository.checkEmailExists(email)
    }

    suspend fun performEmailPasswordLogin(email: String, password: String): com.example.data.repository.LoginResult {
        return repository.performEmailPasswordLogin(email, password)
    }

    suspend fun performEmailPasswordSignup(email: String, name: String, phone: String, password: String): com.example.data.repository.SignupResult {
        return repository.performEmailPasswordSignup(email, name, phone, password)
    }


    suspend fun requestPasswordReset(email: String): Boolean {
        return repository.requestPasswordResetByEmail(email)
    }

    fun requestPasswordResetByEmail(email: String) {
        viewModelScope.launch { repository.requestPasswordResetByEmail(email) }
    }

    fun verifyPasswordResetCode(email: String, code: String) {
        viewModelScope.launch {
            repository.verifyPasswordResetCode(email, code)
        }
    }

    suspend fun verifyPasswordReset(email: String, code: String): Boolean {
        return repository.verifyPasswordResetCode(email, code)
    }

    suspend fun performGoogleLogin(idToken: String, email: String, name: String, avatarUrl: String): Boolean {
        return repository.performGoogleLogin(idToken, email, name, avatarUrl)
    }

    // Visit Profile Screen — Senior fix: cancel previous collectors to avoid memory leak on repeated visits
    private var merchantProfileJob: Job? = null
    private var merchantProductsJob: Job? = null
    private var merchantReelsJob: Job? = null

    fun viewMerchantProfile(merchantId: String) {
        merchantProfileJob?.cancel()
        merchantProductsJob?.cancel()
        merchantReelsJob?.cancel()
        _profileLoading.value = true
        merchantProfileJob = viewModelScope.launch {
            try {
                val merchant = repository.getMerchantProfile(merchantId)
                if (merchant != null) {
                    _viewingMerchant.value = merchant
                }
            } finally {
                _profileLoading.value = false
            }
        }
        merchantProductsJob = viewModelScope.launch {
            repository.getProductsByMerchant(merchantId).collect {
                _viewingMerchantProducts.value = it
            }
        }
        merchantReelsJob = viewModelScope.launch {
            repository.getReelsByMerchant(merchantId).collect {
                _viewingMerchantReels.value = it
            }
        }
        _currentScreen.value = "merchant_profile"
    }

    fun clearViewingMerchantJobs() {
        merchantProfileJob?.cancel()
        merchantProductsJob?.cancel()
        merchantReelsJob?.cancel()
    }

    // Perform purchase via backend API
    fun makePurchase(productId: String, count: Int, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val success = repository.purchaseProduct(productId, count)
            onComplete(success)
        }
    }

    // Moderation check before compiling product & reel
    fun inspectAndGenerateAd(
        title: String,
        category: String,
        desc: String,
        onEvaluationResult: (Boolean, String, String) -> Unit
    ) {
        _moderationLoading.value = true
        _moderationViolation.value = null
        _moderationSuccessDesc.value = null

        viewModelScope.launch {
            val result = getSalesCoachResponse.moderateContent(
                title = title,
                description = desc,
                category = category,
                targetLanguageName = _appLanguage.value.displayName
            )
            _moderationLoading.value = false
            when (result) {
                is Result.Success -> {
                    val moderationResult = result.data
                    if (moderationResult.isSafe) {
                        _moderationSuccessDesc.value = moderationResult.generatedDescription
                        onEvaluationResult(true, "", moderationResult.generatedDescription)
                    } else {
                        _moderationViolation.value = moderationResult.reason
                        onEvaluationResult(false, moderationResult.reason, "")
                    }
                }
                is Result.Error -> {
                    _moderationViolation.value = result.error.message ?: "خطأ في التحقق من المحتوى"
                    onEvaluationResult(false, result.error.message ?: "خطأ في التحقق من المحتوى", "")
                }
                is Result.Loading -> {}
            }
        }
    }

    fun getCompetitivePriceSuggestion(title: String, description: String, category: String) {
        if (title.isBlank() || description.isBlank()) return
        _isPricingLoading.value = true
        _suggestedPriceState.value = null
        viewModelScope.launch {
            val suggestion = getSalesCoachResponse.getPriceSuggestion(
                title = title,
                description = description,
                category = category,
                targetLanguageName = _appLanguage.value.displayName
            )
            _suggestedPriceState.value = when (suggestion) {
                is Result.Success -> suggestion.data
                is Result.Error -> "خطأ: ${suggestion.error.message}"
                is Result.Loading -> null
            }
            _isPricingLoading.value = false
        }
    }

    fun clearSuggestedPrice() {
        _suggestedPriceState.value = null
        _isPricingLoading.value = false
    }

    fun refreshLatestFeed() {
        _isRefreshing.value = true
        viewModelScope.launch {
            // P1 FIX: await actual sync work — previous code cleared the spinner
            // after a fixed 300ms while sync continued in background.
            try {
                repository.syncProductsFromServer()
                repository.syncReelsFromServer()
            } catch (_: Exception) { /* sync failures surface via flows */ }
            finally { _isRefreshing.value = false }
        }
    }

    fun addProductAndReel(
        title: String,
        description: String,
        category: String,
        quantity: Int,
        price: Double,
        currency: String,
        logoUri: String,
        imagesUris: String = "",
        reelsUri: String,
        whatsappNumber: String? = null
    ) {
        viewModelScope.launch {
            repository.addProduct(
                title = title,
                description = description,
                category = category,
                quantity = quantity,
                price = price,
                currency = currency,
                logoUri = logoUri,
                imagesUris = imagesUris,
                reelsUri = reelsUri,
                merchantPhone = whatsappNumber
            )
        }
    }

    fun deleteProduct(id: String) {
        viewModelScope.launch {
            repository.deleteProduct(id)
        }
    }

    fun updateProduct(product: com.example.data.database.ProductEntity) {
        viewModelScope.launch {
            repository.updateProduct(product)
        }
    }

    // Sales Coach AI Assistant Chat - use AIViewModel for this functionality
    fun clearCoachChat() {
        viewModelScope.launch {
            repository.clearChat()
        }
    }

    /**
     * P1 view-count: debounced server increment with 1/user/day guard via
     * SharedPrefs timestamp. Call after reel visible >3s. Best-effort.
     */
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

    /**
     * P1 FIX: deep-link fallback — fetch a single reel from the server when it is
     * not in the local top-500 (new, unlisted, or not-yet-synced). Inserts into
     * Room so the UI (collecting sortedReels) picks it up reactively.
     */
    fun fetchReelById(reelId: String) {        viewModelScope.launch {
            try {
                val resp = aiApiService.getReelById(reelId)
                if (!resp.isSuccessful) return@launch
                val dto = resp.body() ?: return@launch
                repository.insertReel(
                    com.example.data.database.ReelEntity(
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
                        merchantAvatar = dto.merchantAvatar
                    )
                )
            } catch (_: Exception) { /* offline — empty state stays with retry */ }
        }
    }

    fun toggleReelLike(reelId: String, productId: String?) {        viewModelScope.launch {
            val isLikedNow = engagementRepository.toggleLikedReel(reelId)

            // Track liked categories for recommendation algorithm
            if (productId != null) {
                val category = allProducts.value.find { it.id == productId }?.category
                if (category != null) {
                    engagementRepository.updateLikedCategory(category, if (isLikedNow) 1 else -1)
                }
            }

            // Update likesCount in Room database (authoritative state passed
            // through so counts/server never diverge from the UI toggle).
            repository.toggleReelLike(reelId, productId, isLikedNow)

            // Also add/remove the associated product to/from favorites
            if (productId != null) {
                engagementRepository.setFavorite(productId, isLikedNow)
            }

            // Add a local notification when user likes a listing
            if (isLikedNow) {
                val matchedReel = allReels.value.find { it.id == reelId }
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

    fun setReelReaction(reelId: String, reaction: String?) {
        viewModelScope.launch {
            engagementRepository.setReaction(reelId, reaction)
            // Add a local notification when a reaction is posted
            if (reaction != null) {
                val matchedReel = allReels.value.find { it.id == reelId }
                val rxTranslated = when (reaction) {
                    "fire" -> "حار"
                    "star" -> "مميز"
                    "recommend" -> "رائعة"
                    "buy" -> "يريد الشراء"
                    else -> reaction
                }
                val textMsg = if (matchedReel != null) {
                    "لقد تلقى المنتج ${matchedReel.description.take(15)} تفاعلاً جديداً: $rxTranslated"
                } else {
                    "تلقى مقطع الريلز الخاص بك تفاعلاً جديداً: $rxTranslated"
                }
                addNotification(textMsg)
            }
        }
    }

    // Clear Viewed Merchant Profile (for Back navigation) — cancel collectors to free RAM
    fun clearViewingMerchant() {
        clearViewingMerchantJobs()
        _viewingMerchant.value = null
        _viewingMerchantProducts.value = emptyList()
        _viewingMerchantReels.value = emptyList()
    }

    override fun onCleared() {
        super.onCleared()
        clearViewingMerchantJobs()
    }

    // Add In-App Notification
    private fun addNotification(text: String) {
        val nextNotif = InAppNotification(
            id = java.util.UUID.randomUUID().toString(),
            text = text
        )
        _notifications.value = listOf(nextNotif) + _notifications.value
    }

    // Mark All Notifications as Read on panel opening
    fun markAllNotificationsAsRead() {
        val updated = _notifications.value.map { it.copy(isRead = true) }
        _notifications.value = updated
    }

    // Draft persistence — delegated to DraftRepository (single source)
    fun updateDraftTitle(value: String) = draftRepository.updateTitle(value)
    fun updateDraftPrice(value: String) = draftRepository.updatePrice(value)
    fun updateDraftVideoUrl(value: String) = draftRepository.updateVideoUrl(value)
    fun updateDraftDescription(value: String) = draftRepository.updateDescription(value)
    fun updateDraftCategoryIndex(value: Int) = draftRepository.updateCategoryIndex(value)
    fun clearDraft() = draftRepository.clear()

    // Comment actions - Real PostgreSQL-logged updates
    fun getCommentsForReel(reelId: String): Flow<List<CommentEntity>> {
        return repository.getCommentsForReel(reelId)
    }

    fun syncCommentsFromServer(reelId: String) {
        viewModelScope.launch { repository.syncCommentsFromServer(reelId) }
    }

    fun addCommentToReel(reelId: String, text: String, imageUri: android.net.Uri? = null, onComplete: () -> Unit = {}) {
        if (text.trim().isBlank() && imageUri == null) return
        // Offline: rfed wad7 w ma tms7ch composer (caller kaymseh ghir f onComplete).
        if (!com.example.core.util.ConnectivityUtil.isOnline(getApplication())) {
            android.widget.Toast.makeText(getApplication(), "لا يوجد اتصال — تعذر إرسال التعليق", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        viewModelScope.launch {
            try {
                val newlyCreated = repository.addComment(reelId, text.trim(), imageUri)
                // Ila tswira matrf3atch (server tafi aw format), golha l user
                // bach maytsdamch mli ychof placeholder.
                if (imageUri != null && newlyCreated.imageUrl.isBlank()) {
                    android.widget.Toast.makeText(getApplication(), "تم إرسال النص بدون الصورة (تعذر رفعها)", android.widget.Toast.LENGTH_LONG).show()
                }
                addNotification("تعليق جديد: ${newlyCreated.commentText.take(15)} من ${newlyCreated.merchantName}")
                onComplete()
            } catch (e: Exception) {
                android.util.Log.e("ShopVM", "addCommentToReel failed reel=$reelId", e)
                android.widget.Toast.makeText(getApplication(), "تعذر إرسال التعليق، حاول مجدداً", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun deleteCommentFromReel(commentId: String) {
        viewModelScope.launch {
            repository.deleteComment(commentId)
        }
    }

    // Search history — delegated to EngagementRepository (single source)
    fun addSearchQuery(query: String) { viewModelScope.launch { engagementRepository.addSearchQuery(query) } }
    fun removeSearchQuery(query: String) { viewModelScope.launch { engagementRepository.removeSearchQuery(query) } }
    fun clearSearchHistory() { viewModelScope.launch { engagementRepository.clearSearchHistory() } }

    // ── Messages ──────────────────────────────────────────────────
    fun fetchMessages() {
        viewModelScope.launch {
            // Root-cause fix: legacy GET /api/v1/messages returns CONVERSATIONS
            // on the server (not messages) so parsing always failed and the
            // list never updated. Use the canonical conversations endpoint.
            try {
                val response = aiApiService.getConversations()
                if (response.isSuccessful) {
                    _messages.value = (response.body() ?: emptyList()).map { c ->
                        com.example.data.ai.dto.MessageConversationDto(
                            id = c.id,
                            name = c.name.ifBlank { "محادثة" },
                            avatarInitial = c.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "؟",
                            avatarColor = "#7C3AED",
                            lastMessage = c.lastMessage,
                            time = c.time,
                            unreadCount = c.unreadCount,
                            isOnline = c.otherUserOnline,
                            otherUserId = c.otherUserId,
                            otherUserAvatar = c.otherUserAvatar
                        )
                    }
                }
            } catch (e: Exception) {
                // Keep last-known list; ChatViewModel surfaces sync errors.
            }
        }
    }
}

// In-App Notification Data Transfer Object model matching NO-EMOJI constraint
data class InAppNotification(
    val id: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isRead: Boolean = false
)
