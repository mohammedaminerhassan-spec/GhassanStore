package com.example.ui.viewmodel
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.domain.Result
import com.example.data.database.ProductEntity
import com.example.data.repository.EngagementRepository
import com.example.data.repository.ShopRepository
import com.example.data.repository.ProductAddResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import com.example.data.repository.ServerProductPagingSource
import com.example.ui.state.userErrorString
@HiltViewModel
class ProductViewModel @Inject constructor(
    application: Application,
    private val repository: ShopRepository,
    private val secureStorage: com.example.core.security.SecureStorage,
    private val engagementRepository: EngagementRepository,
    private val aiApiService: com.example.data.ai.remote.AiApiService
) : AndroidViewModel(application) {
    private val _allProducts = MutableStateFlow<List<ProductEntity>>(emptyList())
    val allProducts: StateFlow<List<ProductEntity>> = _allProducts.asStateFlow()
    // The signed-in merchant. Screens that manage the catalogue need it to
    // scope the list to the current seller.
    val currentUser = repository.currentUser
    private val _merchantProducts = MutableStateFlow<List<ProductEntity>>(emptyList())
    val merchantProducts: StateFlow<List<ProductEntity>> = _merchantProducts.asStateFlow()
    val favoriteProductIds: StateFlow<Set<String>> = engagementRepository.favoriteProductIds
    /**
     * Favorites-mode list source for Home (replaces its old 300-row catalogue
     * collect + in-memory filter): resolved by id from Room, bounded at 500.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val favoriteProductsList: StateFlow<List<ProductEntity>> = favoriteProductIds
        .map { it.take(500).toList() }
        .distinctUntilChanged()
        .flatMapLatest { ids ->
            if (ids.isEmpty()) kotlinx.coroutines.flow.flowOf(emptyList())
            else repository.observeProductsByIds(ids)
        }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), emptyList())
    private val _showOnlyFavorites = MutableStateFlow(false)
    val showOnlyFavorites: StateFlow<Boolean> = _showOnlyFavorites.asStateFlow()
    fun setShowOnlyFavorites(show: Boolean) {
        _showOnlyFavorites.value = show
    }
    val products: StateFlow<List<ProductEntity>> = _allProducts.asStateFlow()
    // NOTE: `products` and `allProducts` are two names for the same backing
    // flow. They cannot be merged to one name yet: Dashboard/AiChat/Chat
    // screens (J shard) still collect `allProducts` while Home/Categories/
    // ProductDetails collect `products`. Main agent: dedupe once J removes
    // its catalogue collects.
    // (VM-side filteredProducts deleted: zero screen readers — Home applies
    // its own category/search/favorite filtering in derivedStateOf.)
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    // Draft field block deleted: grep showed zero screen readers (AddProduct
    // owns its form state via rememberSaveable).
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()
    fun setSearchQuery(q: String) { _searchQuery.value = q }
    /**
     * 300ms-debounced view of [searchQuery] for feed queries: Home feeds its
     * text field into the VM-owned [searchQuery] and consumes this for both
     * the Room paging source and the server pagedProducts source, so a query
     * restart happens once per pause in typing, not per keystroke.
     */
    @OptIn(FlowPreview::class)
    val debouncedSearchQuery: StateFlow<String> = _searchQuery
        .debounce(300)
        .distinctUntilChanged()
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), "")
    /**
     * Pure catalog merge for CategoriesBrowser (remote page wins, local
     * matches fill in, deduped by id). Runs on the caller's dispatcher —
     * the screen invokes it inside produceState(Dispatchers.Default).
     */
    fun mergeCatalogProducts(
        remote: List<ProductEntity>,
        local: List<ProductEntity>,
        category: String,
        query: String
    ): List<ProductEntity> {
        val cleanQuery = query.trim().lowercase()
        val localMatches = local.filter { p ->
            val catMatch = category == "الكل" || p.category.trim().equals(category, ignoreCase = true)
            val qMatch = cleanQuery.isEmpty() ||
                p.title.lowercase().contains(cleanQuery) ||
                p.description.lowercase().contains(cleanQuery) ||
                p.merchantName.lowercase().contains(cleanQuery) ||
                p.category.lowercase().contains(cleanQuery)
            catMatch && qMatch
        }
        val byId = LinkedHashMap<String, ProductEntity>()
        remote.forEach { byId[it.id] = it }
        localMatches.forEach { if (!byId.containsKey(it.id)) byId[it.id] = it }
        return byId.values.toList()
    }
    @OptIn(FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun pagedLocalProducts(category: String, query: String = ""): Flow<PagingData<ProductEntity>> =
        repository.getPagedLocalProducts(category, query).cachedIn(viewModelScope)
    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    val pagedProducts: Flow<PagingData<ProductEntity>> = _searchQuery
        .debounce(300)
        .distinctUntilChanged()
        .flatMapLatest { q ->
            Pager(PagingConfig(pageSize = 20, enablePlaceholders = false, initialLoadSize = 20)) {
                ServerProductPagingSource(aiApiService = aiApiService, query = q)
            }.flow
        }
        .cachedIn(viewModelScope)
    val searchHistory: StateFlow<List<String>> = engagementRepository.searchHistory
    fun addSearchQuery(query: String) {
        viewModelScope.launch { engagementRepository.addSearchQuery(query) }
        setSearchQuery(query)
    }
    fun removeSearchQuery(query: String) {
        viewModelScope.launch { engagementRepository.removeSearchQuery(query) }
    }
    fun clearSearchHistory() {
        viewModelScope.launch { engagementRepository.clearSearchHistory() }
    }
    private var loadJob: Job? = null
    private var merchantJob: Job? = null
    init {
        loadAllProducts()
        // First install / empty local cache: fetch exactly one server page.
        // Existing cached catalogues never trigger a startup re-download.
        viewModelScope.launch {
            try {
                val cached = repository.getRecentProducts(1).first()
                val token = secureStorage.getString(com.example.core.security.SecureStorage.KEY_AUTH_TOKEN, null)
                val online = com.example.core.util.ConnectivityUtil.isOnline(getApplication())
                if (cached.isEmpty() && online && !token.isNullOrBlank()) {
                    repository.syncProductsFromServer(maxPages = 1)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) { }
        }
    }
    fun loadAllProducts() {
        loadJob?.cancel()
        _isLoading.value = true
        loadJob = viewModelScope.launch {
            repository.getRecentProducts(300)
                .catch {
                    _isLoading.value = false
                    // This is a generic catalogue message. It must not replace a
                    // specific error from another in-flight operation (add,
                    // merchant load, refresh) that the UI still needs to show.
                    if (_error.value.isNullOrBlank()) {
                        _error.value = "تعذر تحميل المنتجات"
                    }
                }
                .collect { products ->
                    _allProducts.value = products
                    _isLoading.value = false
                }
        }
    }
    fun loadMerchantProducts(merchantId: String) {
        merchantJob?.cancel()
        _merchantProducts.value = emptyList()
        merchantJob = viewModelScope.launch {
            repository.getRecentProductsByMerchant(merchantId, limit = 100)
                .catch { _error.value = "تعذر تحميل منتجات التاجر" }
                .collect { products ->
                    _merchantProducts.value = products
                }
        }
    }
    override fun onCleared() {
        super.onCleared()
        merchantJob?.cancel()
        loadJob?.cancel()
    }
    suspend fun fetchProductById(productId: String): ProductEntity? =
        repository.fetchProductById(productId)
    suspend fun fetchCatalogProducts(
        category: String?,
        search: String?,
        cursor: String? = null
    ): Pair<List<ProductEntity>, String?> =
        repository.fetchCatalogProducts(category, search, cursor)
    fun refreshProducts() {
        _isRefreshing.value = true
        productsExhausted = false
        viewModelScope.launch {
            try {
                // One page only: the rest of the feed is loaded when the
                // user scrolls to the end of the list.
                try { repository.syncProductsFromServer(maxPages = 1) } catch (_: Exception) { }
                loadAllProducts()
            } catch (_: Exception) { }
            finally { _isRefreshing.value = false }
        }
    }

    // ---- Lazy pagination -------------------------------------------------
    // The product feed is NOT downloaded in one go. The next page is
    // requested when the user reaches the end of the list, so the phone
    // only holds what has been looked at and the server is not asked for
    // thousands of rows by every user at the same time.
    private var loadingMoreProducts = false
    private var productsExhausted = false
    private val _serverPageRevision = MutableStateFlow(0)
    val serverPageRevision: StateFlow<Int> = _serverPageRevision.asStateFlow()
    fun hasMoreServerProductPages(): Boolean = !productsExhausted && repository.hasMoreProductPages()
    fun loadMoreProducts() {
        if (loadingMoreProducts || productsExhausted) return
        loadingMoreProducts = true
        viewModelScope.launch {
            var completedAttempt = false
            try {
                val cursorAdvanced = repository.loadMoreProducts()
                if (!cursorAdvanced && !repository.hasMoreProductPages()) productsExhausted = true
                completedAttempt = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the cursor retryable; the bounded UI burst/manual continuation
                // can recover from temporary network/server errors.
                completedAttempt = true
            } finally {
                loadingMoreProducts = false
                // Always publish a completed attempt, not only a successful cursor
                // advance; otherwise an IOException leaves the infinite scroll idle
                // with no revision event to trigger a retry or expose manual loading.
                if (completedAttempt) _serverPageRevision.value += 1
            }
        }
    }
    // Delivery-company selection is collected in AddProductScreen but there is
    // no delivery-company field in ProductEntity, ProductStore.addProduct or the
    // server product DTO. Forwarding it would require a data-layer and backend
    // schema change, so it is deliberately not exposed here instead of being
    // accepted and silently dropped.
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
        instagramLink: String = "",
        barcodeValue: String = "",
        barcodeImageUri: String = "",
        barcodeType: String = "",
        onResult: ((ProductAddResult) -> Unit)? = null
    ) {
        _isLoading.value = true
        publishJob?.cancel()
        publishJob = viewModelScope.launch {
            try {
                val result = repository.addProduct(title, description, category, quantity, price, currency, logoUri, imagesUris, reelsUri, null, latitude, longitude, address, commercialZone, facebookLink, instagramLink, whatsappNumber ?: "", barcodeValue, barcodeImageUri, barcodeType)
                if (result.acceptedByServer) {
                    // (draft state deleted with the draft block — nothing to clear)
                } else if (result.savedLocally) {
                    _error.value = "تم الحفظ محلياً وسينشر تلقائياً عند توفر الاتصال"
                } else {
                    _error.value = "تعذر إرسال المنتج إلى الخادم"
                }
                onResult?.invoke(result)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = userErrorString(e)
                onResult?.invoke(ProductAddResult(false, false, "error", false))
            } finally {
                _isLoading.value = false
            }
        }
    }
    private var publishJob: Job? = null
    /** Cancel an in-flight publish (AddProduct back-confirm / cancel button). */
    fun cancelAddProduct() {
        publishJob?.cancel()
        publishJob = null
        _isLoading.value = false
    }
    val isPublishing: StateFlow<Boolean> = _isLoading.asStateFlow()
    fun updateProduct(product: ProductEntity, onResult: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch {
            val ok = try {
                repository.updateProduct(product)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            onResult?.invoke(ok)
        }
    }
    fun deleteProduct(id: String, onResult: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch {
            val ok = try {
                repository.deleteProduct(id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            onResult?.invoke(ok)
        }
    }
    // purchaseProduct deleted: zero UI callers (ProductDetails orders via
    // OrdersViewModel.submitOrder / OrdersRepository.submitOrder).
    fun toggleFavorite(productId: String) {
        viewModelScope.launch { engagementRepository.toggleFavorite(productId) }
    }
    fun toggleShowOnlyFavorites() {
        _showOnlyFavorites.value = !_showOnlyFavorites.value
    }
    fun clearError() { _error.value = null }
}
