package com.example.core.di
import android.content.Context
import com.example.core.security.SecureStorage
import com.example.core.security.StorageKeys
import com.example.data.ai.local.AiCacheDao
import com.example.data.ai.remote.AiApiService
import com.example.data.ai.remote.AiContentModerationService
import com.example.data.ai.remote.AuthApiService
import com.example.data.ai.remote.PayPalApiService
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
import com.example.core.common.ApplicationScope
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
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
        @ApplicationScope appScope: CoroutineScope,
        aiApiService: AiApiService,
        @StorageClient storageClient: okhttp3.OkHttpClient,
        authApiService: AuthApiService,
        moderationService: AiContentModerationService,
        payPalService: PayPalApiService,
        chatWsClient: com.example.data.websocket.ChatWebSocketClient,
        draftRepository: com.example.data.repository.DraftRepository,
        engagementRepository: com.example.data.repository.EngagementRepository,
        ordersRepository: com.example.data.repository.OrdersRepository,
        @javax.inject.Named("refresh_client") refreshClient: okhttp3.OkHttpClient
    ): ShopRepository = ShopRepository(context, shopDao, secureStorage, appScope, aiApiService, storageClient, authApiService, moderationService, payPalService, chatWsClient, draftRepository, engagementRepository, ordersRepository, refreshClient)
    @Provides
    @Singleton
    fun provideAuthRepository(
        shopRepository: ShopRepository,
        authApiService: AuthApiService
    ): com.example.domain.repository.AuthRepositoryInterface =
        AuthRepositoryImpl(shopRepository, authApiService)
    @Provides
    @Singleton
    fun provideMerchantRepository(
        shopRepository: ShopRepository,
        authApiService: AuthApiService
    ): com.example.domain.repository.MerchantRepositoryInterface =
        MerchantRepositoryImpl(shopRepository, authApiService)
    @Provides
    @Singleton
    fun provideReelRepository(
        shopRepository: ShopRepository,
        engagementRepository: com.example.data.repository.EngagementRepository
    ): com.example.domain.repository.ReelRepositoryInterface =
        ReelRepositoryImpl(shopRepository, engagementRepository)
    @Provides
    @Singleton
    fun provideMessageRepository(
        shopRepository: ShopRepository
    ): com.example.domain.repository.MessageRepositoryInterface =
        MessageRepositoryImpl(shopRepository)
    @Provides
    @Singleton
    fun provideNotificationRepository(
        shopRepository: ShopRepository,
        aiApiService: AiApiService
    ): com.example.domain.repository.NotificationRepositoryInterface =
        NotificationRepositoryImpl(shopRepository, aiApiService)
    @Provides
    @Singleton
    fun provideAiProductAnalysisRepositoryImpl(
        aiCacheDao: AiCacheDao,
        aiApiService: AiApiService,
        shopDao: ShopDao
    ): AiProductAnalysisRepositoryImpl =
        AiProductAnalysisRepositoryImpl(
            cacheDao = aiCacheDao,
            aiApiService = aiApiService,
            localProductsProvider = { shopDao.getProductsSync(limit = 200, offset = 0) }
        )
    @Provides
    @Singleton
    fun provideAiProductAnalysisRepository(
        impl: AiProductAnalysisRepositoryImpl
    ): com.example.domain.repository.ai.IAiProductAnalysisRepository = impl
    @Provides
    @Singleton
    fun provideSemanticSearchRepository(
        aiCacheDao: AiCacheDao,
        aiApiService: AiApiService,
        shopDao: ShopDao
    ): com.example.domain.repository.ai.ISemanticSearchRepository =
        SemanticSearchRepositoryImpl(aiCacheDao, aiApiService) {
            shopDao.getProductsSync(limit = 200, offset = 0)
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
        apiService: com.example.data.ai.remote.PayPalApiService
    ): com.example.domain.repository.PayPalRepository =
        PayPalRepositoryImpl(apiService)
    @Provides
    @Singleton
    fun provideSearchRankingRepository(
        aiCacheDao: AiCacheDao,
        aiApiService: AiApiService
    ): com.example.domain.repository.ai.ISearchRankingRepository =
        SearchRankingRepositoryImpl(aiCacheDao, aiApiService)
    @Provides
    @Singleton
    fun provideMarketplaceAnalyticsRepository(
        aiCacheDao: AiCacheDao,
        aiApiService: AiApiService
    ): com.example.domain.repository.ai.IMarketplaceAnalyticsRepository =
        MarketplaceAnalyticsRepositoryImpl(aiCacheDao, aiApiService)
    @Provides
    @Singleton
    fun provideDashboardAnalyticsRepository(
        aiApiService: AiApiService
    ): com.example.domain.repository.ai.IDashboardAnalyticsRepository =
        com.example.data.ai.repository.DashboardAnalyticsRepositoryImpl(aiApiService)
    @Provides
    @Singleton
    fun provideRecommendationRepository(
        aiCacheDao: AiCacheDao,
        aiApiService: AiApiService,
        shopDao: ShopDao
    ): com.example.domain.repository.ai.IRecommendationRepository =
        RecommendationRepositoryImpl(aiCacheDao, aiApiService) {
            shopDao.getProductsSync(limit = 200, offset = 0)
        }
    @Provides
    @Singleton
    fun provideNotificationIntelligenceRepository(
        aiCacheDao: AiCacheDao,
        aiProductAnalysisRepository: AiProductAnalysisRepositoryImpl,
        aiApiService: AiApiService,
        shopDao: ShopDao
    ): com.example.domain.repository.ai.INotificationIntelligenceRepository =
        NotificationIntelligenceRepositoryImpl(
            aiCacheDao,
            aiProductAnalysisRepository,
            aiApiService
        ) {
            shopDao.getProductsSync(limit = 200, offset = 0)
        }
    @Provides
    @Singleton
    fun provideVisionAiRepository(
        aiCacheDao: AiCacheDao,
        aiApiService: AiApiService,
        @ApplicationContext appContext: Context
    ): com.example.domain.repository.ai.IVisionAiRepository =
        VisionAiRepositoryImpl(aiCacheDao, aiApiService, appContext)
}
