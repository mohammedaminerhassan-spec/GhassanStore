package com.example.ui.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
import com.example.data.repository.ShopRepository
import com.example.domain.model.ai.ImageAnalysis
import com.example.domain.model.ai.ImageResolution
import com.example.domain.model.ai.PriceAssessment
import com.example.domain.model.ai.PriceRealism
import com.example.domain.model.ai.ProductAnalysisResult
import com.example.domain.model.ai.ResolutionQuality
import com.example.domain.model.ai.TextQualityAnalysis
import com.example.domain.repository.ai.IAiProductAnalysisRepository
import com.example.domain.usecase.ai.AnalyzeImageUseCase
import com.example.domain.usecase.ai.AnalyzeProductImagesUseCase
import com.example.domain.usecase.ai.AnalyzeProductUseCase
import com.example.domain.usecase.ai.AnalyzeReelVideoUseCase
import com.example.domain.usecase.ai.GenerateSmartNotificationUseCase
import com.example.domain.usecase.ai.GetMarketplaceAnalyticsUseCase
import com.example.domain.usecase.ai.GetRecommendationsUseCase
import com.example.domain.usecase.ai.GetSalesCoachResponseUseCase
import com.example.domain.usecase.ai.ModerateContentUseCase
import com.example.domain.usecase.ai.RankProductFeedUseCase
import com.example.domain.usecase.ai.SemanticSearchUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
class AIViewModelTest {

    @get:Rule
    var instantExecutorRule = InstantTaskExecutorRule()

    private val dispatcher = UnconfinedTestDispatcher()

    private val analyzeProductUseCase: AnalyzeProductUseCase = mock()
    private val getRecommendationsUseCase: GetRecommendationsUseCase = mock()
    private val semanticSearchUseCase: SemanticSearchUseCase = mock()
    private val rankProductFeedUseCase: RankProductFeedUseCase = mock()
    private val getMarketplaceAnalyticsUseCase: GetMarketplaceAnalyticsUseCase = mock()
    private val generateSmartNotificationUseCase: GenerateSmartNotificationUseCase = mock()
    private val analyzeImageUseCase: AnalyzeImageUseCase = mock()
    private val moderateContentUseCase: ModerateContentUseCase = mock()
    private val analyzeReelVideoUseCase: AnalyzeReelVideoUseCase = mock()
    private val analyzeProductImagesUseCase: AnalyzeProductImagesUseCase = mock()
    private val getSalesCoachResponseUseCase: GetSalesCoachResponseUseCase = mock()
    private val aiProductAnalysisRepository: IAiProductAnalysisRepository = mock()
    private val shopRepository: ShopRepository = mock()

    private lateinit var viewModel: AIViewModel

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        whenever(shopRepository.getAllProducts()).thenReturn(flowOf(emptyList()))
        whenever(shopRepository.getAllReels()).thenReturn(flowOf(emptyList<ReelEntity>()))
        viewModel = AIViewModel(
            ApplicationProvider.getApplicationContext(),
            analyzeProductUseCase,
            getRecommendationsUseCase,
            semanticSearchUseCase,
            rankProductFeedUseCase,
            getMarketplaceAnalyticsUseCase,
            generateSmartNotificationUseCase,
            analyzeImageUseCase,
            moderateContentUseCase,
            analyzeReelVideoUseCase,
            analyzeProductImagesUseCase,
            getSalesCoachResponseUseCase,
            aiProductAnalysisRepository,
            shopRepository
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `analyzeProduct - success stores analysis result`() = runTest {
        val product = ProductEntity(
            id = "prod_1",
            title = "Test",
            description = "Desc",
            category = "Electronics",
            quantity = 1,
            price = 100.0,
            currency = "MAD",
            logoUri = "",
            imagesUris = "",
            reelsUri = "",
            merchantId = "merch_1",
            merchantName = "Test",
            merchantPhone = "212"
        )
        val analysis = ProductAnalysisResult(
            productId = "prod_1",
            imageAnalysis = ImageAnalysis(
                score = 1f,
                resolution = ImageResolution(100, 100, 0.01f, ResolutionQuality.LOW),
                isBlurry = false,
                blurScore = 0f,
                lightingScore = 1f,
                backgroundScore = 1f,
                productVisibilityScore = 1f,
                angleScore = 1f,
                isCropped = false,
                appearsFake = false,
                fakeConfidence = 0f,
                isDuplicate = false,
                issues = emptyList()
            ),
            titleAnalysis = TextQualityAnalysis(1f, 10, true, emptyList(), emptyList(), "ar", 1f, emptyList()),
            descriptionAnalysis = TextQualityAnalysis(1f, 50, true, emptyList(), emptyList(), "ar", 1f, emptyList()),
            categoryAccuracy = 1f,
            priceRealism = PriceRealism(true, 100.0, 0f, "MAD", PriceAssessment.FAIR),
            overallScore = 85f,
            confidenceScore = 0.9f,
            completenessScore = 0.8f,
            suggestions = emptyList(),
            warnings = emptyList(),
            recommendedImprovements = emptyList(),
            estimatedRankingBoost = 0f,
            readyToPublish = true
        )
        whenever(analyzeProductUseCase(product)).thenReturn(Result.success(analysis))

        viewModel.analyzeProduct(product)

        assert(viewModel.analysisResult.value == analysis)
        assert(!viewModel.isAnalyzing.value)
        verify(analyzeProductUseCase).invoke(product)
    }

    @Test
    fun `analyzeProduct - failure sets error`() = runTest {
        val product = ProductEntity(
            id = "prod_1",
            title = "Test",
            description = "Desc",
            category = "Electronics",
            quantity = 1,
            price = 100.0,
            currency = "MAD",
            logoUri = "",
            imagesUris = "",
            reelsUri = "",
            merchantId = "merch_1",
            merchantName = "Test",
            merchantPhone = "212"
        )
        whenever(analyzeProductUseCase(product)).thenReturn(Result.failure(Exception("boom")))

        viewModel.analyzeProduct(product)

        assert(viewModel.analysisResult.value == null)
        assert(viewModel.error.value == "boom")
    }
}
