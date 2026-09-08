package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.security.SecureStorage
import com.example.data.ai.local.AiCacheType
import com.example.data.ai.remote.AiApiService
import com.example.data.ai.repository.*
import com.example.data.database.ProductEntity
import com.example.data.database.ShopDatabase
import com.example.domain.model.ai.*
import com.example.domain.repository.ai.SignalType
import com.example.domain.usecase.ai.*
import com.example.ui.ai.state.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit

// ══════════════════════════════════════════════════════════
// AI PRODUCT ANALYSIS VIEWMODEL
// ══════════════════════════════════════════════════════════
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class AiProductAnalysisViewModel @Inject constructor(
    application: Application,
    private val aiApiService: AiApiService
) : AndroidViewModel(application) {

    private val database by lazy { ShopDatabase.getDatabase(application) }

    private var localProductsProvider: () -> List<ProductEntity> = { emptyList() }
    fun setProductsProvider(provider: () -> List<ProductEntity>) { localProductsProvider = provider }

    // P0.2 FIX: No BuildConfig.GEMINI_API_KEY in APK — all AI via backend with auth
    private val repository by lazy { AiProductAnalysisRepositoryImpl(
        cacheDao = database.aiCacheDao(),
        aiApiService = aiApiService,
        geminiApiKey = "",
        localProductsProvider = localProductsProvider
    ) }
    private val useCase by lazy { AnalyzeProductUseCase(repository) }

    private val _state = MutableStateFlow<ProductAnalysisState>(ProductAnalysisState.Idle)
    val state: StateFlow<ProductAnalysisState> = _state.asStateFlow()

    // Map of productId -> score for displaying badges
    private val _productScores = MutableStateFlow<Map<String, Float>>(emptyMap())
    val productScores: StateFlow<Map<String, Float>> = _productScores.asStateFlow()

    fun analyzeProduct(product: ProductEntity) {
        viewModelScope.launch {
            _state.value = ProductAnalysisState.Loading
            useCase(product).fold(
                onSuccess = { result ->
                    _state.value = ProductAnalysisState.Success(result)
                    // Update scores map — atomic to avoid lost updates under concurrency.
                    _productScores.update { it + (product.id to result.overallScore) }
                },
                onFailure = { e ->
                    _state.value = ProductAnalysisState.Error(e.message ?: "خطأ في التحليل")
                }
            )
        }
    }

    fun analyzeBatch(products: List<ProductEntity>) {
        viewModelScope.launch {
            // Root-cause fix: unbounded sequential loop (100 products = 100
            // serial requests, one failure invisible). Bounded parallelism (3)
            // with per-item isolation; failures surface per product id.
            val semaphore = kotlinx.coroutines.sync.Semaphore(3)
            val failures = java.util.Collections.synchronizedList(mutableListOf<String>())
            kotlinx.coroutines.supervisorScope {
                val jobs: List<kotlinx.coroutines.Deferred<kotlin.Result<com.example.domain.model.ai.ProductAnalysisResult>>> = products.take(100).map { product ->
                    async {
                        semaphore.withPermit {
                            val result = useCase(product)
                            result.onSuccess { analysis ->
                                // P0 FIX: atomic update — `value +` from N coroutines raced and dropped scores.
                                _productScores.update { it + (product.id to analysis.overallScore) }
                            }.onFailure {
                                failures.add(product.id)
                            }
                            result
                        }
                    }
                }
                jobs.forEach { job ->
                    try { job.await() } catch (_: Exception) { /* isolated above */ }
                }
            }
            if (failures.isNotEmpty()) {
                _state.value = ProductAnalysisState.Error("تعذر تحليل ${failures.size} منتج")
            }
        }
    }

    fun forceRefresh(product: ProductEntity) {
        viewModelScope.launch {
            _state.value = ProductAnalysisState.Loading
            useCase.forceFresh(product).fold(
                onSuccess = { _state.value = ProductAnalysisState.Success(it) },
                onFailure = { _state.value = ProductAnalysisState.Error(it.message ?: "خطأ") }
            )
        }
    }

    fun reset() { _state.value = ProductAnalysisState.Idle }
}

// ══════════════════════════════════════════════════════════
// SEARCH RANKING VIEWMODEL
// ══════════════════════════════════════════════════════════
@HiltViewModel
class SearchRankingViewModel @Inject constructor(
    application: Application,
    private val aiApiService: AiApiService
) : AndroidViewModel(application) {

    private val database by lazy { ShopDatabase.getDatabase(application) }

    private val repository = SearchRankingRepositoryImpl(cacheDao = database.aiCacheDao(), aiApiService = aiApiService)
    private val useCase = RankProductFeedUseCase(repository)

    private val _state = MutableStateFlow<SearchRankingState>(SearchRankingState.Idle)
    val state: StateFlow<SearchRankingState> = _state.asStateFlow()

    fun rankFeed(
        products: List<ProductEntity>,
        userId: String? = null,
        page: Int = 0
    ) {
        viewModelScope.launch {
            _state.value = SearchRankingState.Loading
            val profile = if (userId != null) UserInterestProfile(
                userId = userId,
                viewedCategories = emptyMap(),
                searchedTerms = emptyList(),
                favoritedProductIds = emptyList(),
                viewedProductIds = emptyList(),
                sessionProductIds = emptyList(),
                priceRange = null,
                preferredCurrencies = listOf("MAD")
            ) else null

            useCase(products, profile, FeedSection.MAIN_FEED, page).fold(
                onSuccess = { ranked ->
                    _state.value = SearchRankingState.Success(ranked)
                },
                onFailure = { e ->
                    _state.value = SearchRankingState.Error(e.message ?: "خطأ في الترتيب")
                }
            )
        }
    }

    fun recordSignal(productId: String, signal: SignalType, userId: String? = null) {
        viewModelScope.launch { useCase.recordSignal(productId, signal, userId) }
    }
}

// ══════════════════════════════════════════════════════════
// MARKETPLACE ANALYTICS VIEWMODEL
// ══════════════════════════════════════════════════════════
@HiltViewModel
class MarketplaceAnalyticsViewModel @Inject constructor(
    application: Application,
    private val aiApiService: AiApiService
) : AndroidViewModel(application) {

    private val database by lazy { ShopDatabase.getDatabase(application) }

    private val repository = MarketplaceAnalyticsRepositoryImpl(cacheDao = database.aiCacheDao(), aiApiService = aiApiService)
    private val useCase = GetMarketplaceAnalyticsUseCase(repository)

    private val _state = MutableStateFlow<AnalyticsState>(AnalyticsState.Idle)
    val state: StateFlow<AnalyticsState> = _state.asStateFlow()

    fun loadReport(type: ReportType = ReportType.WEEKLY) {
        viewModelScope.launch {
            _state.value = AnalyticsState.Loading
            useCase(type).fold(
                onSuccess = { _state.value = AnalyticsState.Success(it) },
                onFailure = { _state.value = AnalyticsState.Error(it.message ?: "خطأ") }
            )
        }
    }

    fun trackView(productId: String, userId: String? = null) {
        viewModelScope.launch { useCase.recordView(productId, userId) }
    }

    fun trackClick(productId: String, userId: String? = null) {
        viewModelScope.launch { useCase.recordClick(productId, userId) }
    }

    fun trackSearch(query: String, results: Int) {
        viewModelScope.launch { useCase.recordSearch(query, results) }
    }
}

// ══════════════════════════════════════════════════════════
// RECOMMENDATION VIEWMODEL
// ══════════════════════════════════════════════════════════
@HiltViewModel
class RecommendationViewModel @Inject constructor(
    application: Application,
    private val aiApiService: AiApiService
) : AndroidViewModel(application) {

    private val database by lazy { ShopDatabase.getDatabase(application) }

    // Products provider reference (set from ShopViewModel's allProducts)
    private var localProductsProvider: () -> List<ProductEntity> = { emptyList() }
    fun setProductsProvider(provider: () -> List<ProductEntity>) { localProductsProvider = provider }

    private val repositoryFactory by lazy { RecommendationRepositoryImpl(
        cacheDao = database.aiCacheDao(),
        aiApiService = aiApiService,
        localProductsProvider = localProductsProvider
    ) }
    private val useCaseFactory by lazy { GetRecommendationsUseCase(repositoryFactory) }

    private val _state = MutableStateFlow<RecommendationState>(RecommendationState.Idle)
    val state: StateFlow<RecommendationState> = _state.asStateFlow()

    fun loadRecommendations(
        userId: String? = null,
        favoritedIds: List<String> = emptyList(),
        viewedIds: List<String> = emptyList(),
        categoryInterests: Map<String, Int> = emptyMap()
    ) {
        viewModelScope.launch {
            _state.value = RecommendationState.Loading
            val profile = if (userId != null || favoritedIds.isNotEmpty()) {
                UserInterestProfile(
                    userId = userId ?: "anonymous",
                    viewedCategories = categoryInterests,
                    searchedTerms = emptyList(),
                    favoritedProductIds = favoritedIds,
                    viewedProductIds = viewedIds,
                    sessionProductIds = emptyList(),
                    priceRange = null,
                    preferredCurrencies = listOf("MAD")
                )
            } else null

            useCaseFactory(userId, profile).fold(
                onSuccess = { _state.value = RecommendationState.Success(it) },
                onFailure = { _state.value = RecommendationState.Error(it.message ?: "خطأ") }
            )
        }
    }
}

// ══════════════════════════════════════════════════════════
// SEMANTIC SEARCH VIEWMODEL
// ══════════════════════════════════════════════════════════
@HiltViewModel
class SemanticSearchViewModel @Inject constructor(
    application: Application,
    private val aiApiService: AiApiService
) : AndroidViewModel(application) {

    private val database by lazy { ShopDatabase.getDatabase(application) }

    private var localProductsProvider: () -> List<ProductEntity> = { emptyList() }
    fun setProductsProvider(provider: () -> List<ProductEntity>) { localProductsProvider = provider }

    private val repositoryFactory by lazy { SemanticSearchRepositoryImpl(
        cacheDao = database.aiCacheDao(),
        aiApiService = aiApiService,
        localProductsProvider = localProductsProvider
    ) }
    private val useCaseFactory by lazy { SemanticSearchUseCase(repositoryFactory) }

    private val _state = MutableStateFlow<SemanticSearchState>(SemanticSearchState.Idle)
    val state: StateFlow<SemanticSearchState> = _state.asStateFlow()

    private val _suggestions = MutableStateFlow<List<SearchSuggestion>>(emptyList())
    val suggestions: StateFlow<List<SearchSuggestion>> = _suggestions.asStateFlow()

    private val _trendingSearches = MutableStateFlow<List<String>>(emptyList())
    val trendingSearches: StateFlow<List<String>> = _trendingSearches.asStateFlow()

    fun search(query: String, page: Int = 0, category: String? = null) {
        if (query.isBlank()) { _state.value = SemanticSearchState.Idle; return }
        viewModelScope.launch {
            _state.value = SemanticSearchState.Loading
            useCaseFactory(SemanticSearchRequest(query = query, page = page, categoryFilter = category)).fold(
                onSuccess = { _state.value = SemanticSearchState.Success(it) },
                onFailure = { _state.value = SemanticSearchState.Error(it.message ?: "خطأ في البحث") }
            )
        }
    }

    fun autocomplete(query: String) {
        if (query.length < 2) { _suggestions.value = emptyList(); return }
        viewModelScope.launch {
            _suggestions.value = useCaseFactory.autocomplete(query)
        }
    }

    fun loadTrending() {
        viewModelScope.launch {
            _trendingSearches.value = useCaseFactory.getTrending()
        }
    }

    fun clearSearch() { _state.value = SemanticSearchState.Idle; _suggestions.value = emptyList() }
}

// ══════════════════════════════════════════════════════════
// NOTIFICATION INTELLIGENCE VIEWMODEL
// ══════════════════════════════════════════════════════════
@HiltViewModel
class NotificationIntelligenceViewModel @Inject constructor(
    application: Application,
    private val aiApiService: AiApiService
) : AndroidViewModel(application) {

    private val database by lazy { ShopDatabase.getDatabase(application) }

    private var localProductsProvider: () -> List<ProductEntity> = { emptyList() }
    fun setProductsProvider(provider: () -> List<ProductEntity>) { localProductsProvider = provider }

    private val analysisRepoFactory by lazy { AiProductAnalysisRepositoryImpl(
        cacheDao = database.aiCacheDao(),
        aiApiService = aiApiService,
        geminiApiKey = "",
        localProductsProvider = localProductsProvider
    ) }

    private val repositoryFactory by lazy { NotificationIntelligenceRepositoryImpl(
        cacheDao = database.aiCacheDao(),
        productAnalysisRepo = analysisRepoFactory,
        aiApiService = aiApiService,
        localProductsProvider = localProductsProvider
    ) }
    private val useCaseFactory by lazy { GenerateSmartNotificationUseCase(repositoryFactory) }

    private val _state = MutableStateFlow<NotificationState>(NotificationState.Idle)
    val state: StateFlow<NotificationState> = _state.asStateFlow()

    fun generateNotifications(merchantId: String) {
        viewModelScope.launch {
            _state.value = NotificationState.Loading
            useCaseFactory(merchantId).fold(
                onSuccess = { list ->
                    val unread = list.count { !it.isRead }
                    _state.value = NotificationState.Success(list, unread)
                },
                onFailure = { _state.value = NotificationState.Error(it.message ?: "خطأ") }
            )
        }
    }

    fun markRead(notificationId: String) {
        viewModelScope.launch { useCaseFactory.markRead(notificationId) }
        val current = (_state.value as? NotificationState.Success) ?: return
        val updated = current.notifications.map {
            if (it.id == notificationId) it.copy(isRead = true) else it
        }
        _state.value = NotificationState.Success(updated, updated.count { !it.isRead })
    }

    fun dismiss(notificationId: String) {
        viewModelScope.launch { useCaseFactory.dismiss(notificationId) }
        val current = (_state.value as? NotificationState.Success) ?: return
        val updated = current.notifications.filter { it.id != notificationId }
        _state.value = NotificationState.Success(updated, updated.count { !it.isRead })
    }
}


