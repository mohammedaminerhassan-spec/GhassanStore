package com.example.ui.viewmodel
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.domain.Result as AppResult
import com.example.domain.usecase.ai.GetSalesCoachResponseUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.example.ui.state.userErrorString
/**
 * Sales-coach chat only. The 9 dead use-case injections (analyzeProduct,
 * recommendations, semantic search, ranking, marketplace analytics, smart
 * notifications, vision, moderation, reel analysis, product images) and
 * their flows were deleted: grep showed zero callers — this VM exposed only
 * coach + price suggestion, and getPriceSuggestion itself had no UI caller.
 * (Domain implementations are deleted separately by the data/domain shard.)
 */
@HiltViewModel
class AIViewModel @Inject constructor(
    application: Application,
    private val getSalesCoachResponseUseCase: GetSalesCoachResponseUseCase
) : AndroidViewModel(application) {
    private val _coachMessages = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val coachMessages: StateFlow<List<Pair<String, String>>> = _coachMessages.asStateFlow()
    private val _isCoachLoading = MutableStateFlow(false)
    val isCoachLoading: StateFlow<Boolean> = _isCoachLoading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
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
        _error.value = null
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
                    is AppResult.Error -> "عذراً، حدث خطأ. ${userErrorString(response.error)}"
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
    fun clearError() { _error.value = null }
}
