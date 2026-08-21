package com.example.ui.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import com.example.core.security.SecureStorage
import com.example.data.database.ProductEntity
import com.example.data.repository.ShopRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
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

    private lateinit var viewModel: ProductViewModel

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        whenever(repository.getAllProducts()).thenReturn(flowOf(emptyList()))
        viewModel = ProductViewModel(
            ApplicationProvider.getApplicationContext(),
            repository,
            secureStorage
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
        whenever(repository.getAllProducts()).thenReturn(flowOf(products))

        viewModel.loadAllProducts()

        assert(viewModel.products.value == products)
    }

    @Test
    fun `addProduct - delegates to repository with null merchant phone`() = kotlinx.coroutines.runBlocking {
        viewModel.addProduct("title", "desc", "cat", 1, 100.0, "MAD", "logo", "", "", "212600000000")

        verify(repository).addProduct(
            "title", "desc", "cat", 1, 100.0, "MAD", "logo", "", "",
            null, 0.0, 0.0, "", "", "", "212600000000"
        )
        Unit
    }

    @Test
    fun `toggleFavorite - toggles and persists`() {
        viewModel.toggleFavorite("product_1")

        assert("product_1" in viewModel.favoriteProductIds.value)

        viewModel.toggleFavorite("product_1")

        assert("product_1" !in viewModel.favoriteProductIds.value)
        verify(secureStorage).putStringSet("favorite_products", viewModel.favoriteProductIds.value)
    }
}