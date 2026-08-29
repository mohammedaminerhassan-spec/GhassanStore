package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.domain.Result
import com.example.core.security.SecureStorage
import com.example.data.database.MerchantEntity
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
import com.example.data.repository.ShopRepository
import com.example.domain.repository.MerchantRepositoryInterface
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class ProfileViewModel @Inject constructor(
    application: Application,
    private val merchantRepository: MerchantRepositoryInterface,
    private val shopRepository: ShopRepository,
    private val secureStorage: SecureStorage
) : AndroidViewModel(application) {

    private val _currentProfile = MutableStateFlow<MerchantEntity?>(null)
    val currentProfile: StateFlow<MerchantEntity?> = _currentProfile

    private val _visitingProfile = MutableStateFlow<MerchantEntity?>(null)
    val visitingProfile: StateFlow<MerchantEntity?> = _visitingProfile

    private val _visitorFollowers = MutableStateFlow(0)
    val visitorFollowers: StateFlow<Int> = _visitorFollowers

    private val _visitingProducts = MutableStateFlow<List<ProductEntity>>(emptyList())
    val visitingProducts: StateFlow<List<ProductEntity>> = _visitingProducts

    private val _visitingReels = MutableStateFlow<List<ReelEntity>>(emptyList())
    val visitingReels: StateFlow<List<ReelEntity>> = _visitingReels

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _isProfileLoading = MutableStateFlow(false)
    val isProfileLoading: StateFlow<Boolean> = _isProfileLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _isPremium = MutableStateFlow(secureStorage.getBoolean("is_premium", false))
    val isPremium: StateFlow<Boolean> = _isPremium

    private val _subscriptionPlan = MutableStateFlow(secureStorage.getString("subscription_plan", "") ?: "")
    val subscriptionPlan: StateFlow<String> = _subscriptionPlan

    val subscriptionTier: StateFlow<com.example.domain.model.SubscriptionTier> = combine(_isPremium, _subscriptionPlan) { premium, plan ->
        com.example.domain.model.SubscriptionManager.getTier(premium, plan)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.example.domain.model.SubscriptionTier.FREE)

    fun loadCurrentProfile(userId: String) {
        _isLoading.value = true
        viewModelScope.launch {
            val result = merchantRepository.getMerchantProfile(userId)
            _isLoading.value = false
            when (result) {
                is Result.Success -> _currentProfile.value = result.data
                is Result.Error -> _error.value = result.error.message
                else -> {}
            }
        }
    }

    fun visitMerchantProfile(merchantId: String) {
        _isProfileLoading.value = true
        // Refresh premium state from storage (may have changed on the subscription screen)
        _isPremium.value = secureStorage.getBoolean("is_premium", false)
        _subscriptionPlan.value = secureStorage.getString("subscription_plan", "") ?: ""
        viewModelScope.launch {
            val profileResult = merchantRepository.getMerchantProfile(merchantId)
            when (profileResult) {
                is Result.Success -> {
                    _visitingProfile.value = profileResult.data
                }
                is Result.Error -> _error.value = profileResult.error.message
                else -> {}
            }
            _isProfileLoading.value = false
        }
        viewModelScope.launch {
            shopRepository.getFollowerCount(merchantId).collect { count ->
                _visitorFollowers.value = count
            }
        }
        // جلب منتجات و ريلز التاجر من السيرفر مباشرة — يضمن ظهورها في البروفايل حتى لو لم تكن في الكاش المحلي
        // هذا يحل مشكلة "reels لا تظهر في بروفايل شخص آخر"
        viewModelScope.launch {
            var serverOk = false
            try {
                val prodResp = com.example.data.ai.remote.AiApiClient.service.getProducts(page = 1, limit = 100, merchantId = merchantId)
                if (prodResp.isSuccessful) {
                    val dtos = prodResp.body() ?: emptyList()
                    _visitingProducts.value = dtos.map { dto ->
                        com.example.data.database.ProductEntity(
                            id = dto.id, title = dto.title, description = dto.description,
                            category = dto.category, quantity = dto.quantity, price = dto.price,
                            currency = dto.currency, logoUri = dto.logoUri, imagesUris = "",
                            reelsUri = "", merchantId = dto.merchantId, merchantName = dto.merchantName,
                            merchantPhone = "", likes = 0, rating = 4.8f
                        )
                    }
                    serverOk = true
                }
            } catch (_: Exception) {}
            if (!serverOk) {
                try {
                    val local = shopRepository.getProductsByMerchant(merchantId).first()
                    if (local.isNotEmpty()) _visitingProducts.value = local
                } catch (_: Exception) {}
            }
        }
        viewModelScope.launch {
            var serverOk = false
            try {
                val reelResp = com.example.data.ai.remote.AiApiClient.service.getReels(page = 1, limit = 100, merchantId = merchantId)
                if (reelResp.isSuccessful) {
                    val dtos = reelResp.body() ?: emptyList()
                    _visitingReels.value = dtos.map { dto ->
                        com.example.data.database.ReelEntity(
                            id = dto.id, productId = dto.productId, videoUri = dto.videoUri,
                            description = dto.description, viewsCount = dto.viewsCount,
                            likesCount = dto.likesCount, merchantId = dto.merchantId,
                            merchantName = dto.merchantName, merchantAvatar = dto.merchantAvatar
                        )
                    }
                    serverOk = true
                }
            } catch (_: Exception) {}
            if (!serverOk) {
                try {
                    val local = shopRepository.getReelsByMerchant(merchantId).first()
                    if (local.isNotEmpty()) _visitingReels.value = local
                } catch (_: Exception) {}
            }
        }
    }

    fun clearVisitingProfile() {
        _visitingProfile.value = null
        _visitingProducts.value = emptyList()
        _visitingReels.value = emptyList()
        _visitorFollowers.value = 0
    }

    fun updateProfile(name: String, phone: String, avatar: String, cover: String) {
        _isLoading.value = true
        viewModelScope.launch {
            val result = merchantRepository.updateProfile(name, phone, avatar, cover)
            _isLoading.value = false
            when (result) {
                is Result.Success -> _currentProfile.value = result.data
                is Result.Error -> _error.value = result.error.message
                else -> {}
            }
        }
    }

    fun createConversation(userId: String, otherUserName: String, otherUserAvatar: String, onComplete: (String?) -> Unit) {
        _isLoading.value = true
        viewModelScope.launch {
            val convId = shopRepository.getOrCreateConversation(userId, otherUserName, otherUserAvatar)
            _isLoading.value = false
            onComplete(convId)
        }
    }

    fun clearError() { _error.value = null }
}