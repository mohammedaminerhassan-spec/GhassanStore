package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.domain.Result
import com.example.data.database.ProductEntity
import com.example.data.repository.ShopRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@HiltViewModel
class ProductViewModel @Inject constructor(
    application: Application,
    private val repository: ShopRepository,
    private val secureStorage: com.example.core.security.SecureStorage
) : AndroidViewModel(application) {

    // All products
    private val _allProducts = MutableStateFlow<List<ProductEntity>>(emptyList())
    val allProducts: StateFlow<List<ProductEntity>> = _allProducts

    // Merchant products
    private val _merchantProducts = MutableStateFlow<List<ProductEntity>>(emptyList())
    val merchantProducts: StateFlow<List<ProductEntity>> = _merchantProducts

    // Favorites
    private val _favoriteProductIds = MutableStateFlow<Set<String>>(secureStorage.getStringSet("favorite_products", emptySet()))
    val favoriteProductIds: StateFlow<Set<String>> = _favoriteProductIds

    private val _showOnlyFavorites = MutableStateFlow(false)
    val showOnlyFavorites: StateFlow<Boolean> = _showOnlyFavorites



    fun setShowOnlyFavorites(show: Boolean) {
        _showOnlyFavorites.value = show
    }

    // Alias for backward compatibility
    val products: StateFlow<List<ProductEntity>> = _allProducts

    // Filtered products
    val filteredProducts: StateFlow<List<ProductEntity>> = combine(allProducts, favoriteProductIds, showOnlyFavorites) { products, favorites, showFav ->
        if (showFav) products.filter { it.id in favorites } else products
    }.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), emptyList())

    // Loading states
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    // Draft state for creating products
    private val _draftTitle = MutableStateFlow("")
    val draftTitle: StateFlow<String> = _draftTitle

    private val _draftDescription = MutableStateFlow("")
    val draftDescription: StateFlow<String> = _draftDescription

    private val _draftPrice = MutableStateFlow("")
    val draftPrice: StateFlow<String> = _draftPrice

    private val _draftQuantity = MutableStateFlow(1)
    val draftQuantity: StateFlow<Int> = _draftQuantity

    private val _draftCategory = MutableStateFlow("")
    val draftCategory: StateFlow<String> = _draftCategory

    private val _draftCurrency = MutableStateFlow("MAD")
    val draftCurrency: StateFlow<String> = _draftCurrency

    private val _draftLogoUri = MutableStateFlow("")
    val draftLogoUri: StateFlow<String> = _draftLogoUri

    private val _draftImagesUris = MutableStateFlow("")
    val draftImagesUris: StateFlow<String> = _draftImagesUris

    private val _draftReelsUri = MutableStateFlow("")
    val draftReelsUri: StateFlow<String> = _draftReelsUri

    private val _draftWhatsAppNumber = MutableStateFlow("")
    val draftWhatsAppNumber: StateFlow<String> = _draftWhatsAppNumber

    private val _searchHistory = MutableStateFlow<List<String>>(emptyList())
    val searchHistory: StateFlow<List<String>> = _searchHistory

    fun addSearchQuery(query: String) {
        val current = _searchHistory.value.toMutableList()
        current.remove(query)
        current.add(0, query)
        _searchHistory.value = current.take(10)
    }

    fun removeSearchQuery(query: String) {
        val current = _searchHistory.value.toMutableList()
        current.remove(query)
        _searchHistory.value = current
    }

    fun clearSearchHistory() {
        _searchHistory.value = emptyList()
    }

    init {
        val savedFavs = secureStorage.getStringSet("favorite_products", emptySet()) ?: emptySet()
        _favoriteProductIds.value = savedFavs.toSet()
        loadAllProducts()
    }

    // Managed collection: re-invoking loadAllProducts cancels the previous
    // collector instead of stacking duplicates.
    private var allProductsJob: Job? = null
    private var merchantProductsJob: Job? = null

    fun loadAllProducts() {
        _isLoading.value = true
        allProductsJob?.cancel()
        allProductsJob = viewModelScope.launch {
            repository.getAllProducts().collect { products ->
                _allProducts.value = products
                _isLoading.value = false
            }
        }
    }

    fun loadMerchantProducts(merchantId: String) {
        merchantProductsJob?.cancel()
        merchantProductsJob = viewModelScope.launch {
            repository.getProductsByMerchant(merchantId).collect { products ->
                _merchantProducts.value = products
            }
        }
    }

    fun refreshProducts() {
        _isRefreshing.value = true
        viewModelScope.launch {
            repository.syncProductsFromServer()
            loadAllProducts()
            _isRefreshing.value = false
        }
    }

    fun addProduct(
        title: String,
        description: String,
        category: String,
        quantity: Int,
        price: Double,
        currency: String,
        logoUri: String,
        imagesUris: String,
        reelsUri: String,
        whatsappNumber: String?,
        latitude: Double = 0.0,
        longitude: Double = 0.0,
        address: String = "",
        commercialZone: String = "",
        facebookLink: String = "",
        instagramLink: String = ""
    ) {
        _isLoading.value = true
        viewModelScope.launch {
            repository.addProduct(title, description, category, quantity, price, currency, logoUri, imagesUris, reelsUri, null, latitude, longitude, address, commercialZone, facebookLink, instagramLink, whatsappNumber ?: "")
            _isLoading.value = false
            clearDraft()
        }
    }

    fun updateProduct(product: ProductEntity) {
        viewModelScope.launch {
            repository.updateProduct(product)
        }
    }

    fun deleteProduct(id: String) {
        viewModelScope.launch {
            repository.deleteProduct(id)
        }
    }

    fun purchaseProduct(id: String, count: Int, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val success = repository.purchaseProduct(id, count)
            onComplete(success)
        }
    }

    fun toggleFavorite(productId: String) {
        val current = _favoriteProductIds.value.toMutableSet()
        if (current.contains(productId)) {
            current.remove(productId)
        } else {
            current.add(productId)
        }
        _favoriteProductIds.value = current
        secureStorage.putStringSet("favorite_products", current)
    }

    fun toggleShowOnlyFavorites() {
        _showOnlyFavorites.value = !_showOnlyFavorites.value
    }

    fun setDraftTitle(value: String) { _draftTitle.value = value }
    fun setDraftDescription(value: String) { _draftDescription.value = value }
    fun setDraftPrice(value: String) { _draftPrice.value = value }
    fun setDraftQuantity(value: Int) { _draftQuantity.value = value }
    fun setDraftCategory(value: String) { _draftCategory.value = value }
    fun setDraftCurrency(value: String) { _draftCurrency.value = value }
    fun setDraftLogoUri(value: String) { _draftLogoUri.value = value }
    fun setDraftImagesUris(value: String) { _draftImagesUris.value = value }
    fun setDraftReelsUri(value: String) { _draftReelsUri.value = value }
    fun setDraftWhatsAppNumber(value: String) { _draftWhatsAppNumber.value = value }

    fun clearDraft() {
        _draftTitle.value = ""
        _draftDescription.value = ""
        _draftPrice.value = ""
        _draftQuantity.value = 1
        _draftCategory.value = ""
        _draftCurrency.value = "MAD"
        _draftLogoUri.value = ""
        _draftImagesUris.value = ""
        _draftReelsUri.value = ""
        _draftWhatsAppNumber.value = ""
    }

    fun clearError() { _error.value = null }

    companion object {
        val categories = listOf(
            "إلكترونيات", "ملابس", "سيارات", "عقارات", "منزل وحديقة",
            "رياضة", "صحة وجمال", "أطفال", "كتب", "أخرى"
        )
        val currencies = listOf("MAD", "USD", "EUR", "SAR")
    }
}