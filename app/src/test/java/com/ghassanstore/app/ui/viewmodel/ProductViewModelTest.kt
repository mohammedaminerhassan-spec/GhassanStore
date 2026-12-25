package com.ghassanstore.app.ui.viewmodel
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import com.ghassanstore.app.core.security.SecureStorage
import com.ghassanstore.app.data.ai.remote.AiApiService
import com.ghassanstore.app.data.database.ProductEntity
import com.ghassanstore.app.data.repository.EngagementRepository
import com.ghassanstore.app.data.repository.ShopRepository
import com.ghassanstore.app.data.repository.ProductAddResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProductViewModelTest {
    @get:Rule
    var instantExecutorRule = InstantTaskExecutorRule()
    private val dispatcher = UnconfinedTestDispatcher()
    private val repository: ShopRepository = mock()
    private val secureStorage: SecureStorage = mock()
    private val engagementRepository: EngagementRepository = mock()
    private val aiApiService: AiApiService = mock()
    private val favoriteIds = MutableStateFlow(emptySet<String>())
    private lateinit var viewModel: ProductViewModel
    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        whenever(repository.getRecentProducts(300)).thenReturn(flowOf(emptyList()))
        whenever(repository.getRecentProducts(1)).thenReturn(flowOf(emptyList()))
        whenever(engagementRepository.favoriteProductIds).thenReturn(favoriteIds)
        whenever(engagementRepository.searchHistory).thenReturn(MutableStateFlow(emptyList()))
        viewModel = ProductViewModel(
            ApplicationProvider.getApplicationContext(),
            repository,
            secureStorage,
            engagementRepository,
            aiApiService
        )
    }
    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }
    @Test
    fun `loadAllProducts - populates products`() {
        val products = listOf(
            ProductEntity(
                id = "1",
                title = "Product 1",
                description = "Desc",
                category = "Electronics",
                quantity = 1,
                price = 100.0,
                currency = "MAD",
                logoUri = "",
                imagesUris = "",
                reelsUri = "",
                merchantId = "m1",
                merchantName = "Merchant",
                merchantPhone = "212"
            )
        )
        whenever(repository.getRecentProducts(300)).thenReturn(flowOf(products))
        viewModel.loadAllProducts()
        assert(viewModel.products.value == products)
    }
    @Test
    fun `addProduct - delegates to repository with mapped args`() = runTest {
        whenever(repository.addProduct(
            "title", "desc", "cat", 1, 100.0, "MAD", "logo", "", "",
            null, 0.0, 0.0, "", "", "", "", "212600000000", "", "", ""
        )).thenReturn(ProductAddResult(false, false, "pending", true))
        viewModel.addProduct("title", "desc", "cat", 1, 100.0, "MAD", "logo", "", "", "212600000000")
        verify(repository).addProduct(
            "title", "desc", "cat", 1, 100.0, "MAD", "logo", "", "",
            null, 0.0, 0.0, "", "", "", "", "212600000000", "", "", ""
        )
    }
    @Test
    fun `toggleFavorite - delegates to engagement repository`() = runTest {
        viewModel.toggleFavorite("product_1")
        verify(engagementRepository).toggleFavorite("product_1")
    }
}
