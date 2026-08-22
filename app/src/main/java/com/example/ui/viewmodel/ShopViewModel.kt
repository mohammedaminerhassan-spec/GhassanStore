package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.database.ChatHistoryEntity
import com.example.data.database.MerchantEntity
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
import com.example.data.database.CommentEntity
import com.example.data.repository.ShopRepository
import com.example.core.domain.Result
import com.example.core.localization.AppLanguage
import com.example.domain.usecase.ai.GetSalesCoachResponseUseCase
import com.example.ui.state.DraftState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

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
    val repository: ShopRepository,
    private val secureStorage: com.example.core.security.SecureStorage,
    private val getSalesCoachResponse: GetSalesCoachResponseUseCase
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
    private val _reelUploadState = MutableStateFlow<ReelUploadState?>(null)
    val reelUploadState: StateFlow<ReelUploadState?> = _reelUploadState.asStateFlow()

    fun startReelUpload(reelId: String) {
        _reelUploadState.value = ReelUploadState(reelId = reelId, progress = 0.1f)
    }

    fun updateReelUploadProgress(reelId: String, progress: Float) {
        _reelUploadState.value = ReelUploadState(reelId = reelId, progress = progress.coerceIn(0f, 1f))
    }

    fun finishReelUpload() {
        _reelUploadState.value = _reelUploadState.value?.copy(progress = 1f, isDone = true)
        viewModelScope.launch {
            kotlinx.coroutines.delay(2000)
            _reelUploadState.value = null
        }
    }

    fun failReelUpload() {
        _reelUploadState.value = _reelUploadState.value?.copy(hasFailed = true)
        viewModelScope.launch {
            kotlinx.coroutines.delay(3000)
            _reelUploadState.value = null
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

        // Persist locally (works offline, WhatsApp-style reliability)
        viewModelScope.launch {
            repository.persistFollow(targetUserId, !isFollowing)
        }

        // Best-effort backend sync
        viewModelScope.launch {
            try {
                if (isFollowing) {
                    com.example.data.ai.remote.AiApiClient.service.unfollowUser(targetUserId)
                } else {
                    com.example.data.ai.remote.AiApiClient.service.followUser(mapOf("followingId" to targetUserId))
                }
            } catch (_: Exception) {}
        }
    }

    // ── Messages ──────────────────────────────────────────────────
    private val _messages = MutableStateFlow<List<com.example.data.ai.dto.MessageConversationDto>>(emptyList())
    val messages: StateFlow<List<com.example.data.ai.dto.MessageConversationDto>> = _messages

    init {
        // Sync products & reels & merchants from backend server on startup
        viewModelScope.launch {
            repository.syncProductsFromServer()
            repository.syncReelsFromServer()
            repository.syncMerchantsFromServer()
        }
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

    // Subscription & Premium State — persisted via SecureStorage
    private val _isPremium = MutableStateFlow(
        secureStorage.getBoolean("is_premium", false)
    )
    val isPremium: StateFlow<Boolean> = _isPremium.asStateFlow()

    private val _subscriptionPlan = MutableStateFlow(
        secureStorage.getString("subscription_plan", "") ?: ""
    )
    val subscriptionPlan: StateFlow<String> = _subscriptionPlan.asStateFlow()

    // Subscription tier derived from plan
    val subscriptionTier: StateFlow<com.example.domain.model.SubscriptionTier> = combine(_isPremium, _subscriptionPlan) { premium, plan ->
        com.example.domain.model.SubscriptionManager.getTier(premium, plan)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.example.domain.model.SubscriptionTier.FREE)

    /**
     * PayPal Payment — يستخدم PayPal Orders API v2 عبر Backend C++.
     * يستخدم Chrome Custom Tabs لتجربة دفع أفضل داخل التطبيق.
     */
    fun processPayPalPayment(
        context: android.content.Context,
        planId: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        // Mocked payment flow for testing UI as requested
        viewModelScope.launch {
            try {
                kotlinx.coroutines.delay(1500) // Simulate order creation
                pendingPayPalOrderId = "ORDER-MOCK-${System.currentTimeMillis()}"
                pendingPlanId = planId
                onSuccess()
            } catch (e: Exception) {
                onError("خطأ في الاتصال بالخادم")
            }
        }
    }

    private var pendingPayPalOrderId: String = ""
    private var pendingPlanId: String = ""

    fun capturePayPalOrder(onSuccess: () -> Unit, onError: (String) -> Unit) {
        if (pendingPayPalOrderId.isEmpty()) { onError("لا يوجد طلب دفع معلق"); return }
        // Mocked capture flow for testing UI
        viewModelScope.launch {
            try {
                kotlinx.coroutines.delay(2000) // Simulate capture delay
                activatePremium(pendingPlanId)
                pendingPayPalOrderId = ""
                pendingPlanId = ""
                onSuccess()
            } catch (e: Exception) {
                onError("خطأ في تأكيد الدفع")
            }
        }
    }

    fun checkSubscriptionStatus() {
        viewModelScope.launch {
            try {
                val response = com.example.data.ai.remote.AiApiClient.service.getSubscriptionStatus()
                if (response.isSuccessful) {
                    val sub = response.body()
                    if (sub != null && sub.active) {
                        _isPremium.value = true
                        _subscriptionPlan.value = sub.planId
                        secureStorage.putBoolean("is_premium", true)
                        secureStorage.putString("subscription_plan", sub.planId)
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun deepLinkCapturePayPal(orderId: String) {
        if (orderId.isEmpty()) return
        viewModelScope.launch {
            try {
                val response = com.example.data.ai.remote.AiApiClient.service.capturePayPalOrder(
                    com.example.data.ai.dto.PayPalCaptureRequest(orderId)
                )
                if (response.isSuccessful && response.body()?.success == true) {
                    val planId = com.example.data.ai.remote.AiApiClient.service.getSubscriptionStatus().body()?.planId ?: "premium_monthly"
                    activatePremium(planId)
                }
            } catch (_: Exception) {}
        }
    }

    fun resetPendingPayPalOrder() {
        pendingPayPalOrderId = ""
        pendingPlanId = ""
    }

    fun handlePaymentCallback(uri: android.net.Uri?) {
        if (uri?.host == "payment" && uri.path?.contains("success") == true) {
            val planId = uri.getQueryParameter("planId") ?: "premium_monthly"
            activatePremium(planId)
        }
    }

    fun activatePremium(planId: String) {
        _isPremium.value = true
        _subscriptionPlan.value = planId
        secureStorage.putBoolean("is_premium", true)
        secureStorage.putString("subscription_plan", planId)
        secureStorage.putLong("premium_since", System.currentTimeMillis())
        viewModelScope.launch {
            repository.updatePremiumStatus(planId, true)
        }
    }

    fun cancelSubscription() {
        viewModelScope.launch {
            try {
                com.example.data.ai.remote.AiApiClient.service.cancelSubscription()
            } catch (_: Exception) { }
            repository.updatePremiumStatus("", false)
        }
        _isPremium.value = false
        _subscriptionPlan.value = ""
        secureStorage.putBoolean("is_premium", false)
        secureStorage.putString("subscription_plan", "")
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

            val products = allProducts.value
            val reels = allReels.value
            val user = currentUser.value
            val storeContext = if (products.isNotEmpty() || reels.isNotEmpty()) {
                "معلومات المتجر: ${products.size} منتج نشط، ${reels.size} ريلز منشور." +
                " التاجر: ${user?.name ?: "غير معروف"}."
            } else ""

            val result = com.example.data.groq.GroqService.sendMessage(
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

    // Draft states for Post Reel
    private val _draftState = MutableStateFlow(DraftState())
    val draftState: StateFlow<DraftState> = _draftState.asStateFlow()

    // Favorite products state (revisited loved items)
    private val _favoriteProductIds = MutableStateFlow<Set<String>>(emptySet())
    val favoriteProductIds: StateFlow<Set<String>> = _favoriteProductIds.asStateFlow()
    private val _showOnlyFavorites = MutableStateFlow(false)
    val showOnlyFavorites: StateFlow<Boolean> = _showOnlyFavorites.asStateFlow()
    fun toggleShowOnlyFavorites() { _showOnlyFavorites.value = !_showOnlyFavorites.value }
    fun setShowOnlyFavorites(show: Boolean) { _showOnlyFavorites.value = show }

    // Search history state (last 10 searches)
    private val _searchHistory = MutableStateFlow<List<String>>(emptyList())
    val searchHistory: StateFlow<List<String>> = _searchHistory.asStateFlow()

    // Liked reels state
    private val _likedReelIds = MutableStateFlow<Set<String>>(emptySet())
    val likedReelIds: StateFlow<Set<String>> = _likedReelIds.asStateFlow()

    // Track categories the user has engaged with (for recommendation algorithm)
    private val _likedCategories = MutableStateFlow<Map<String, Int>>(emptyMap())
    val likedCategories: StateFlow<Map<String, Int>> = _likedCategories.asStateFlow()

    // Reel → category lookup cache (derived from linked products)
    private val _reelCategoryMap = MutableStateFlow<Map<String, String>>(emptyMap())

    // Sorted reels based on recommendation algorithm (Facebook-style)
    val sortedReels: StateFlow<List<ReelEntity>> = combine(
        allReels, allProducts, _likedCategories, _reelCategoryMap
    ) { reels, products, likedCats, catMap ->
        if (reels.isEmpty()) return@combine reels

        // Build reel→category map once
        val categoryByReel = catMap.ifEmpty {
            products.associate { p -> p.id to p.category }
        }

        val now = System.currentTimeMillis()
        reels.map { reel ->
            val category = categoryByReel[reel.productId] ?: ""
            val catBoost = likedCats[category] ?: 0
            val freshness = 1.0 - ((now - reel.dateAdded) / 86400000.0 / 30.0).coerceIn(0.0, 1.0)
            val popularity = (reel.likesCount * 3 + reel.viewsCount).toDouble() / 1000.0
            val score = (catBoost * 10.0) + (popularity * 2.0) + (freshness * 5.0)
            reel to score
        }.sortedByDescending { it.second }.map { it.first }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(3000), emptyList())

    // Reel reactions state (Map of reelId to reactionTag, like 'fire', 'star', etc.)
    private val _reelReactions = MutableStateFlow<Map<String, String>>(emptyMap())
    val reelReactions: StateFlow<Map<String, String>> = _reelReactions.asStateFlow()

    init {
        // Load settings preference
        val langCode = secureStorage.getString("lang_code", AppLanguage.ARABIC.code)
        val matchedLang = AppLanguage.values().find { it.code == langCode } ?: AppLanguage.ARABIC
        _appLanguage.value = matchedLang

        val dark = secureStorage.getBoolean("is_dark_theme", true)
        _isDarkTheme.value = dark

        val favs = secureStorage.getStringSet("favorite_products", emptySet()) ?: emptySet()
        _favoriteProductIds.value = favs.toSet()

        // Load search history
        val savedHistory = secureStorage.getStringSet("search_history", emptySet()) ?: emptySet()
        _searchHistory.value = savedHistory.toList().take(10)

        val likedReels = secureStorage.getStringSet("liked_reels", emptySet()) ?: emptySet()
        _likedReelIds.value = likedReels.toSet()

        val savedReactions = secureStorage.getStringSet("reel_reactions_list", emptySet()) ?: emptySet()
        val reactionsMap = savedReactions.mapNotNull {
            val parts = it.split(":", limit = 2)
            if (parts.size == 2) parts[0] to parts[1] else null
        }.toMap()
        _reelReactions.value = reactionsMap

        // Set up sample database trigger when database is empty (since starts empty but we populate merchants)
        // Standard seller insertion handled by repository or login flow

        // Load drafted Post Reel fields
        _draftState.value = DraftState(
            title = secureStorage.getString("draft_title", "") ?: "",
            price = secureStorage.getString("draft_price", "") ?: "",
            videoUrl = secureStorage.getString("draft_video_url", "") ?: "",
            description = secureStorage.getString("draft_description", "") ?: "",
            categoryIndex = secureStorage.getInt("draft_category_index", 0)
        )

        // Build reel→category map for recommendation algorithm
        viewModelScope.launch {
            allProducts.collect { products ->
                _reelCategoryMap.value = products.associate { p -> p.id to p.category }
            }
        }

        // Load reels and mark loading as done when data arrives
        viewModelScope.launch {
            allReels.first { it.isNotEmpty() }
            _reelsLoading.value = false
        }
        // Fallback: if no reels exist, stop loading after a short delay
        viewModelScope.launch {
            kotlinx.coroutines.delay(500)
            if (_reelsLoading.value) _reelsLoading.value = false
        }
    }

    // Switch Language
    fun setLanguage(language: AppLanguage) {
        _appLanguage.value = language
        secureStorage.putString("lang_code", language.code)
    }

    // Switch Theme
    fun setDarkTheme(enabled: Boolean) {
        _isDarkTheme.value = enabled
        secureStorage.putBoolean("is_dark_theme", enabled)
    }

    // Screen Nav
    fun navigateTo(screen: String) {
        _currentScreen.value = screen
    }

    // Logout
    fun logout() {
        viewModelScope.launch {
            repository.logout()
        }
    }

    fun loginWithEmail(email: String, name: String, phone: String) {
        viewModelScope.launch {
            repository.loginWithEmail(email, name, phone)
        }
    }

    fun isValidEmail(email: String): Boolean = repository.isValidEmail(email)
    
    suspend fun checkEmailExists(email: String): Boolean {
        return repository.checkEmailExists(email)
    }

    suspend fun updatePassword(email: String, newPassword: String) {
        repository.updatePassword(email, newPassword)
    }

    suspend fun performEmailPasswordLogin(email: String, password: String): com.example.data.repository.LoginResult {
        return repository.performEmailPasswordLogin(email, password)
    }

    suspend fun performEmailPasswordSignup(email: String, name: String, phone: String, password: String): com.example.data.repository.SignupResult {
        return repository.performEmailPasswordSignup(email, name, phone, password)
    }
    

    suspend fun requestPasswordReset(email: String): Boolean {
        return try {
            val response = com.example.data.ai.remote.AiApiClient.authService.requestPasswordReset(com.example.data.ai.remote.PasswordResetRequestDto(email))
            response.isSuccessful
        } catch (e: Exception) { false }
    }

    fun requestPasswordResetByEmail(email: String) {
        viewModelScope.launch { requestPasswordReset(email) }
    }

    fun verifyPasswordResetCode(email: String, code: String) {
        viewModelScope.launch {
            com.example.data.ai.remote.AiApiClient.authService.verifyResetCode(
                com.example.data.ai.remote.VerifyResetCodeRequestDto(email, code)
            )
        }
    }

    suspend fun verifyPasswordReset(email: String, code: String): Boolean {
        return try {
            val response = com.example.data.ai.remote.AiApiClient.authService.verifyResetCode(
                com.example.data.ai.remote.VerifyResetCodeRequestDto(email, code)
            )
            response.isSuccessful
        } catch (e: Exception) { false }
    }

    suspend fun performGoogleLogin(idToken: String, email: String, name: String, avatarUrl: String): Boolean {
        return repository.performGoogleLogin(idToken, email, name, avatarUrl)
    }

    // Visit Profile Screen
    private var viewingMerchantProductsJob: Job? = null
    private var viewingMerchantReelsJob: Job? = null

    fun viewMerchantProfile(merchantId: String) {
        // Cancel previous collections so repeated visits never stack collectors.
        viewingMerchantProductsJob?.cancel()
        viewingMerchantReelsJob?.cancel()
        _profileLoading.value = true
        viewModelScope.launch {
            val merchant = repository.getMerchantProfile(merchantId)
            _viewingMerchant.value = merchant
            if (merchant != null) {
                viewingMerchantProductsJob = launch {
                    repository.getProductsByMerchant(merchantId).collect {
                        _viewingMerchantProducts.value = it
                    }
                }
                viewingMerchantReelsJob = launch {
                    repository.getReelsByMerchant(merchantId).collect {
                        _viewingMerchantReels.value = it
                    }
                }
            }
            _profileLoading.value = false
        }
        _currentScreen.value = "merchant_profile"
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
            repository.syncProductsFromServer()
            repository.syncReelsFromServer()
            kotlinx.coroutines.delay(300)
            _isRefreshing.value = false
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

    fun toggleReelLike(reelId: String, productId: String?) {
        val currentReels = _likedReelIds.value.toMutableSet()
        val isLikedNow = if (currentReels.contains(reelId)) {
            currentReels.remove(reelId)
            false
        } else {
            currentReels.add(reelId)
            true
        }
        _likedReelIds.value = currentReels
        secureStorage.putStringSet("liked_reels", currentReels)

        // Track liked categories for recommendation algorithm
        if (productId != null) {
            val category = allProducts.value.find { it.id == productId }?.category
            if (category != null) {
                val currentCats = _likedCategories.value.toMutableMap()
                val delta = if (isLikedNow) 1 else -1
                val newCount = (currentCats[category] ?: 0) + delta
                if (newCount <= 0) currentCats.remove(category)
                else currentCats[category] = newCount
                _likedCategories.value = currentCats
            }
        }

        // Update likesCount in Room database
        viewModelScope.launch {
            repository.toggleReelLike(reelId, productId)
        }

        // Also add/remove the associated product to/from favorites
        if (productId != null) {
            val currentProducts = _favoriteProductIds.value.toMutableSet()
            if (isLikedNow) {
                currentProducts.add(productId)
            } else {
                currentProducts.remove(productId)
            }
            _favoriteProductIds.value = currentProducts
            secureStorage.putStringSet("favorite_products", currentProducts)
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

    fun toggleFavoriteProduct(productId: String) {
        val currentProducts = _favoriteProductIds.value.toMutableSet()
        if (currentProducts.contains(productId)) {
            currentProducts.remove(productId)
        } else {
            currentProducts.add(productId)
        }
        _favoriteProductIds.value = currentProducts
        secureStorage.putStringSet("favorite_products", currentProducts)
    }

    fun setReelReaction(reelId: String, reaction: String?) {
        val current = _reelReactions.value.toMutableMap()
        if (reaction == null) {
            current.remove(reelId)
        } else {
            current[reelId] = reaction
        }
        _reelReactions.value = current
        
        val toSave = current.map { "${it.key}:${it.value}" }.toSet()
        secureStorage.putStringSet("reel_reactions_list", toSave)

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

    // Clear Viewed Merchant Profile (for Back navigation)
    fun clearViewingMerchant() {
        viewingMerchantProductsJob?.cancel()
        viewingMerchantReelsJob?.cancel()
        _viewingMerchant.value = null
        _viewingMerchantProducts.value = emptyList()
        _viewingMerchantReels.value = emptyList()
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

    // Draft persistence setters
    fun updateDraftTitle(value: String) {
        _draftState.update { it.copy(title = value) }
        secureStorage.putString("draft_title", value)
    }

    fun updateDraftPrice(value: String) {
        _draftState.update { it.copy(price = value) }
        secureStorage.putString("draft_price", value)
    }

    fun updateDraftVideoUrl(value: String) {
        _draftState.update { it.copy(videoUrl = value) }
        secureStorage.putString("draft_video_url", value)
    }

    fun updateDraftDescription(value: String) {
        _draftState.update { it.copy(description = value) }
        secureStorage.putString("draft_description", value)
    }

    fun updateDraftCategoryIndex(value: Int) {
        _draftState.update { it.copy(categoryIndex = value) }
        secureStorage.putInt("draft_category_index", value)
    }

    // Clear all drafts upon compile/nongraded post action completion
    fun clearDraft() {
        _draftState.value = DraftState()
        secureStorage.remove("draft_title")
        secureStorage.remove("draft_price")
        secureStorage.remove("draft_video_url")
        secureStorage.remove("draft_description")
        secureStorage.remove("draft_category_index")
    }

    // Comment actions - Real PostgreSQL-logged updates
    fun getCommentsForReel(reelId: String): Flow<List<CommentEntity>> {
        return repository.getCommentsForReel(reelId)
    }

    fun addCommentToReel(reelId: String, text: String, onComplete: () -> Unit = {}) {
        if (text.trim().isBlank()) return
        viewModelScope.launch {
            val newlyCreated = repository.addComment(reelId, text.trim())
            addNotification("تعليق جديد: ${newlyCreated.commentText.take(15)} من ${newlyCreated.merchantName}")
            onComplete()
        }
    }

    fun deleteCommentFromReel(commentId: String) {
        viewModelScope.launch {
            repository.deleteComment(commentId)
        }
    }

    // Search history management
    fun addSearchQuery(query: String) {
        if (query.isBlank()) return
        val trimmed = query.trim()
        val updated = (listOf(trimmed) + _searchHistory.value.filter { it != trimmed }).take(10)
        _searchHistory.value = updated
        secureStorage.putStringSet("search_history", updated.toSet())
    }

    fun removeSearchQuery(query: String) {
        val updated = _searchHistory.value.filter { it != query }
        _searchHistory.value = updated
        secureStorage.putStringSet("search_history", updated.toSet())
    }

    fun clearSearchHistory() {
        _searchHistory.value = emptyList()
        secureStorage.remove("search_history")
    }

    // ── Messages ──────────────────────────────────────────────────
    fun fetchMessages() {
        viewModelScope.launch {
            try {
                val response = com.example.data.ai.remote.AiApiClient.service.getMessages()
                if (response.isSuccessful) {
                    _messages.value = response.body() ?: emptyList()
                }
            } catch (e: Exception) {
                // Silently ignore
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
