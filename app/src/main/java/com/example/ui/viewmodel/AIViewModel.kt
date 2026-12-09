package com.example.ui.viewmodel
import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.domain.Result as AppResult
import com.example.domain.repository.ai.IAiProductAnalysisRepository
import com.example.data.database.ProductEntity
import com.example.domain.model.ai.ContentModerationResult
import com.example.domain.model.ai.ProductAnalysisResult
import com.example.domain.model.ai.ReportType
import com.example.domain.model.ai.SemanticSearchRequest
import com.example.domain.model.ai.FeedSection
import com.example.domain.usecase.ai.AnalyzeProductUseCase
import com.example.domain.usecase.ai.GetRecommendationsUseCase
import com.example.domain.usecase.ai.SemanticSearchUseCase
import com.example.domain.usecase.ai.RankProductFeedUseCase
import com.example.domain.usecase.ai.GetMarketplaceAnalyticsUseCase
import com.example.domain.usecase.ai.GenerateSmartNotificationUseCase
import com.example.domain.usecase.ai.AnalyzeImageUseCase
import com.example.domain.usecase.ai.ModerateContentUseCase
import com.example.domain.usecase.ai.AnalyzeReelVideoUseCase
import com.example.domain.usecase.ai.AnalyzeProductImagesUseCase
import com.example.domain.usecase.ai.GetSalesCoachResponseUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
@HiltViewModel
class AIViewModel @Inject constructor(
    application: Application,
    private val analyzeProductUseCase: AnalyzeProductUseCase,
    private val getRecommendationsUseCase: GetRecommendationsUseCase,
    private val semanticSearchUseCase: SemanticSearchUseCase,
    private val rankProductFeedUseCase: RankProductFeedUseCase,
    private val getMarketplaceAnalyticsUseCase: GetMarketplaceAnalyticsUseCase,
    private val generateSmartNotificationUseCase: GenerateSmartNotificationUseCase,
    private val analyzeImageUseCase: AnalyzeImageUseCase,
    private val moderateContentUseCase: ModerateContentUseCase,
    private val analyzeReelVideoUseCase: AnalyzeReelVideoUseCase,
    private val analyzeProductImagesUseCase: AnalyzeProductImagesUseCase,
    private val getSalesCoachResponseUseCase: GetSalesCoachResponseUseCase,
    private val aiProductAnalysisRepository: IAiProductAnalysisRepository,
    private val shopRepository: com.example.data.repository.ShopRepository
) : AndroidViewModel(application) {
    private val _analysisResult = MutableStateFlow<ProductAnalysisResult?>(null)
    val analysisResult: StateFlow<ProductAnalysisResult?> = _analysisResult.asStateFlow()
    private val _isAnalyzing = MutableStateFlow(false)
    val isAnalyzing: StateFlow<Boolean> = _isAnalyzing.asStateFlow()
    private val _moderationResult = MutableStateFlow<ContentModerationResult?>(null)
    val moderationResult: StateFlow<ContentModerationResult?> = _moderationResult.asStateFlow()
    private val _isModerating = MutableStateFlow(false)
    val isModerating: StateFlow<Boolean> = _isModerating.asStateFlow()
    private val _recommendations = MutableStateFlow<List<ProductEntity>>(emptyList())
    val recommendations: StateFlow<List<ProductEntity>> = _recommendations.asStateFlow()
    private val _searchResults = MutableStateFlow<List<ProductEntity>>(emptyList())
    val searchResults: StateFlow<List<ProductEntity>> = _searchResults.asStateFlow()
    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()
    private val _analyticsReport = MutableStateFlow<String?>(null)
    val analyticsReport: StateFlow<String?> = _analyticsReport.asStateFlow()
    private val _isLoadingAnalytics = MutableStateFlow(false)
    val isLoadingAnalytics: StateFlow<Boolean> = _isLoadingAnalytics.asStateFlow()
    private val _coachMessages = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val coachMessages: StateFlow<List<Pair<String, String>>> = _coachMessages.asStateFlow()
    private val _isCoachLoading = MutableStateFlow(false)
    val isCoachLoading: StateFlow<Boolean> = _isCoachLoading.asStateFlow()
    private val _priceSuggestion = MutableStateFlow<String?>(null)
    val priceSuggestion: StateFlow<String?> = _priceSuggestion.asStateFlow()
    private val _isGettingPrice = MutableStateFlow(false)
    val isGettingPrice: StateFlow<Boolean> = _isGettingPrice.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    fun analyzeProduct(product: ProductEntity) {
        _isAnalyzing.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                val result = analyzeProductUseCase(product)
                result.onSuccess { _analysisResult.value = it }
                    .onFailure { _error.value = it.message }
            } finally {
                _isAnalyzing.value = false
            }
        }
    }
    fun moderateContent(title: String, category: String, description: String, videoUrl: String?) {
        _isModerating.value = true
        viewModelScope.launch {
            try {
                when (val result = moderateContentUseCase(title, category, description, videoUrl)) {
                    is AppResult.Success -> _moderationResult.value = result.data
                    is AppResult.Error -> _error.value = result.error.message
                    else -> {}
                }
            } finally {
                _isModerating.value = false
            }
        }
    }
    fun analyzeReelVideo(videoUrl: String, title: String, description: String) {
        _isModerating.value = true
        viewModelScope.launch {
            try {
                when (val result = analyzeReelVideoUseCase(videoUrl, title, description)) {
                    is AppResult.Success -> _moderationResult.value = result.data
                    is AppResult.Error -> _error.value = result.error.message
                    else -> {}
                }
            } finally {
                _isModerating.value = false
            }
        }
    }
    fun analyzeProductImages(imageUrls: List<String>, title: String, description: String) {
        _isModerating.value = true
        viewModelScope.launch {
            try {
                when (val result = analyzeProductImagesUseCase(imageUrls, title, description)) {
                    is AppResult.Success -> _moderationResult.value = result.data
                    is AppResult.Error -> _error.value = result.error.message
                    else -> {}
                }
            } finally {
                _isModerating.value = false
            }
        }
    }
    fun getRecommendations(userId: String) {
        viewModelScope.launch {
            val result = getRecommendationsUseCase(userId)
            result.onSuccess { feed ->
                val products = feed.sections.flatMap { section ->
                    section.items.map { item ->
                        ProductEntity(
                            id = item.productId,
                            title = item.title,
                            description = item.reasonLabel,
                            category = item.category,
                            quantity = 0,
                            price = item.price,
                            currency = item.currency,
                            logoUri = item.logoUri,
                            imagesUris = "",
                            reelsUri = "",
                            merchantId = "",
                            merchantName = item.merchantName,
                            merchantPhone = ""
                        ).resolved()
                    }
                }
                _recommendations.value = products
            }.onFailure { _error.value = it.message }
        }
    }
    fun semanticSearch(query: String, category: String? = null) {
        if (query.isBlank()) return
        _isSearching.value = true
        viewModelScope.launch {
            try {
                val request = SemanticSearchRequest(query = query, categoryFilter = category)
                val result = semanticSearchUseCase(request)
                result.onSuccess { searchResult ->
                    val products = searchResult.results.map { hit ->
                        ProductEntity(
                            id = hit.productId,
                            title = hit.title,
                            description = hit.description,
                            category = hit.category,
                            quantity = 0,
                            price = hit.price,
                            currency = hit.currency,
                            logoUri = hit.logoUri,
                            imagesUris = "",
                            reelsUri = "",
                            merchantId = "",
                            merchantName = hit.merchantName,
                            merchantPhone = ""
                        ).resolved()
                    }
                    _searchResults.value = products
                }.onFailure { _error.value = it.message }
            } finally {
                _isSearching.value = false
            }
        }
    }
    fun rankFeed() {
        viewModelScope.launch {
            val products = shopRepository.getAllProducts().first()
            val result = rankProductFeedUseCase(products)
            result.onFailure { _error.value = it.message }
        }
    }
    fun getMarketplaceAnalytics(type: String = "WEEKLY") {
        _isLoadingAnalytics.value = true
        viewModelScope.launch {
            try {
                val reportType = when (type) {
                    "DAILY" -> ReportType.DAILY
                    "WEEKLY" -> ReportType.WEEKLY
                    "MONTHLY" -> ReportType.MONTHLY
                    else -> ReportType.WEEKLY
                }
                val result = getMarketplaceAnalyticsUseCase(reportType)
                result.onSuccess { report ->
                    // Store the real report, not a placeholder string.
                    _analyticsReport.value = report.toString()
                }.onFailure { _error.value = it.message }
            } finally {
                _isLoadingAnalytics.value = false
            }
        }
    }
    fun generateSmartNotification(userId: String) {
        viewModelScope.launch {
            generateSmartNotificationUseCase(userId)
        }
    }
    fun analyzeImage(imageUrl: String) {
        viewModelScope.launch {
            val uri = Uri.parse(imageUrl)
            val result = analyzeImageUseCase(uri)
            result.onFailure { _error.value = it.message }
        }
    }
    fun sendCoachMessage(
        message: String,
        merchantName: String,
        productsCount: Int,
        reelsCount: Int,
        followersCount: Int,
        language: String,
        products: List<com.example.data.ai.dto.ProductContextDto> = emptyList(),
        reels: List<com.example.data.ai.dto.ReelContextDto> = emptyList(),
        totalViews: Int = 0,
        totalLikes: Int = 0
    ) {
        if (_isCoachLoading.value) return // single-flight: suggestion chips stay tappable while loading
        if (!com.example.core.util.ConnectivityUtil.isOnline(getApplication())) {
            _error.value = "لا يوجد اتصال بالإنترنت. حاول مرة أخرى."
            return
        }
        _isCoachLoading.value = true
        val currentHistory = _coachMessages.value.toMutableList()
        currentHistory.add("user" to message)
        _coachMessages.value = currentHistory
        viewModelScope.launch {
            try {
                val response = getSalesCoachResponseUseCase.getCoachResponse(
                    merchantName = merchantName,
                    productsCount = productsCount,
                    reelsCount = reelsCount,
                    followersCount = followersCount,
                    userMessage = message,
                    chatHistory = currentHistory.dropLast(1),
                    targetLanguageName = language,
                    products = products,
                    reels = reels,
                    totalViews = totalViews,
                    totalLikes = totalLikes
                )
                val responseText = when (response) {
                    is AppResult.Success -> response.data
                    is AppResult.Error -> "عذراً، حدث خطأ: ${response.error.message}"
                    is AppResult.Loading -> ""
                }
                val updatedHistory = _coachMessages.value.toMutableList()
                updatedHistory.add("assistant" to responseText)
                _coachMessages.value = updatedHistory
            } finally {
                // A thrown use case used to leave the typing indicator on forever.
                _isCoachLoading.value = false
            }
        }
    }
    fun clearCoachChat() {
        _coachMessages.value = emptyList()
    }
    fun getPriceSuggestion(title: String, description: String, category: String, language: String) {
        _isGettingPrice.value = true
        viewModelScope.launch {
            try {
                val suggestion = getSalesCoachResponseUseCase.getPriceSuggestion(
                    title = title,
                    description = description,
                    category = category,
                    targetLanguageName = language
                )
                _priceSuggestion.value = when (suggestion) {
                    is AppResult.Success -> suggestion.data
                    is AppResult.Error -> "خطأ: ${suggestion.error.message}"
                    is AppResult.Loading -> null
                }
            } finally {
                _isGettingPrice.value = false
            }
        }
    }
    fun clearPriceSuggestion() {
        _priceSuggestion.value = null
    }
    fun clearError() { _error.value = null }
}
