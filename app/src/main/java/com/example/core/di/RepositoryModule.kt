package com.example.core.di

import android.content.Context
import com.example.core.security.SecureStorage
import com.example.core.security.PasswordHasher
import com.example.data.ai.local.AiCacheDao
import com.example.data.ai.repository.AiProductAnalysisRepositoryImpl
import com.example.data.ai.repository.ContentModerationRepositoryImpl
import com.example.data.ai.repository.PayPalRepositoryImpl
import com.example.data.ai.repository.MarketplaceAnalyticsRepositoryImpl
import com.example.data.ai.repository.NotificationIntelligenceRepositoryImpl
import com.example.data.ai.repository.RecommendationRepositoryImpl
import com.example.data.ai.repository.SearchRankingRepositoryImpl
import com.example.data.ai.repository.SemanticSearchRepositoryImpl
import com.example.data.ai.repository.VisionAiRepositoryImpl
import com.example.data.database.ShopDatabase
import com.example.data.database.ShopDao
import com.example.data.repository.ShopRepository
import com.example.domain.repository.ai.IContentModerationRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object RepositoryModule {

    @Provides
    @Singleton
    fun provideShopDatabase(@ApplicationContext context: Context): ShopDatabase =
        ShopDatabase.getDatabase(context)

    @Provides
    @Singleton
    fun provideShopDao(database: ShopDatabase): ShopDao = database.shopDao()

    @Provides
    @Singleton
    fun provideAiCacheDao(database: ShopDatabase): AiCacheDao = database.aiCacheDao()

    @Provides
    @Singleton
    fun provideShopRepository(
        @ApplicationContext context: Context,
        shopDao: ShopDao,
        secureStorage: SecureStorage,
        @com.example.core.common.ApplicationScope scope: kotlinx.coroutines.CoroutineScope
    ): ShopRepository = ShopRepository(context, shopDao, secureStorage, scope)

    @Provides
    @Singleton
    fun provideAuthRepository(
        shopRepository: ShopRepository
    ): com.example.domain.repository.AuthRepositoryInterface =
        AuthRepositoryImpl(shopRepository)

    @Provides
    @Singleton
    fun provideMerchantRepository(
        shopRepository: ShopRepository
    ): com.example.domain.repository.MerchantRepositoryInterface =
        MerchantRepositoryImpl(shopRepository)

    @Provides
    @Singleton
    fun provideReelRepository(
        shopRepository: ShopRepository
    ): com.example.domain.repository.ReelRepositoryInterface =
        ReelRepositoryImpl(shopRepository)

    @Provides
    @Singleton
    fun provideMessageRepository(
        shopRepository: ShopRepository
    ): com.example.domain.repository.MessageRepositoryInterface =
        MessageRepositoryImpl(shopRepository)

    @Provides
    @Singleton
    fun provideNotificationRepository(
        shopRepository: ShopRepository
    ): com.example.domain.repository.NotificationRepositoryInterface =
        NotificationRepositoryImpl(shopRepository)

    @Provides
    @Singleton
    fun provideGeminiService(): com.example.data.gemini.GeminiService =
        com.example.data.gemini.GeminiService

    @Provides
    @Singleton
    fun provideAiProductAnalysisRepositoryImpl(
        aiCacheDao: AiCacheDao
    ): AiProductAnalysisRepositoryImpl =
        AiProductAnalysisRepositoryImpl(aiCacheDao)

    @Provides
    @Singleton
    fun provideAiProductAnalysisRepository(
        impl: AiProductAnalysisRepositoryImpl
    ): com.example.domain.repository.ai.IAiProductAnalysisRepository = impl

    @Provides
    @Singleton
    fun provideSemanticSearchRepository(
        aiCacheDao: AiCacheDao,
        shopDao: ShopDao
    ): com.example.domain.repository.ai.ISemanticSearchRepository =
        SemanticSearchRepositoryImpl(aiCacheDao) {
            // Offline fallback only — cap to recent products to bound memory usage
            shopDao.getProductsSync(limit = 1_000, offset = 0)
        }

    @Provides
    @Singleton
    fun provideContentModerationRepository(
        apiService: com.example.data.ai.remote.AiContentModerationService
    ): IContentModerationRepository =
        ContentModerationRepositoryImpl(apiService)

    @Provides
    @Singleton
    fun providePayPalRepository(
        apiService: com.example.data.ai.remote.PayPalApiService,
        secureStorage: SecureStorage
    ): com.example.domain.repository.PayPalRepository =
        PayPalRepositoryImpl(apiService, secureStorage)

    @Provides
    @Singleton
    fun provideSearchRankingRepository(
        aiCacheDao: AiCacheDao
    ): com.example.domain.repository.ai.ISearchRankingRepository =
        SearchRankingRepositoryImpl(aiCacheDao)

    @Provides
    @Singleton
    fun provideMarketplaceAnalyticsRepository(
        aiCacheDao: AiCacheDao
    ): com.example.domain.repository.ai.IMarketplaceAnalyticsRepository =
        MarketplaceAnalyticsRepositoryImpl(aiCacheDao)

    @Provides
    @Singleton
    fun provideRecommendationRepository(
        aiCacheDao: AiCacheDao,
        shopDao: ShopDao
    ): com.example.domain.repository.ai.IRecommendationRepository =
        RecommendationRepositoryImpl(aiCacheDao) {
            // Offline fallback only — cap to recent products to bound memory usage
            shopDao.getProductsSync(limit = 1_000, offset = 0)
        }

    @Provides
    @Singleton
    fun provideNotificationIntelligenceRepository(
        aiCacheDao: AiCacheDao,
        aiProductAnalysisRepository: AiProductAnalysisRepositoryImpl,
        shopDao: ShopDao
    ): com.example.domain.repository.ai.INotificationIntelligenceRepository =
        NotificationIntelligenceRepositoryImpl(
            aiCacheDao,
            aiProductAnalysisRepository
        ) {
            // Offline fallback only — cap to recent products to bound memory usage
            shopDao.getProductsSync(limit = 1_000, offset = 0)
        }

    @Provides
    @Singleton
    @Named("gemini_api_key")
    fun provideGeminiApiKey(secureStorage: SecureStorage): String =
        secureStorage.getString("gemini_api_key", "") ?: ""

    @Provides
    @Singleton
    fun provideVisionAiRepository(
        aiCacheDao: AiCacheDao,
        @ApplicationContext context: Context,
        @Named("gemini_api_key") geminiApiKey: String
    ): com.example.domain.repository.ai.IVisionAiRepository =
        VisionAiRepositoryImpl(aiCacheDao, geminiApiKey, context)
}