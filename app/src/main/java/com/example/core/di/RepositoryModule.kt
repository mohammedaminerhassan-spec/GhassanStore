package com.example.core.di
import android.content.Context
import com.example.core.security.SecureStorage
import com.example.data.ai.remote.AiApiService
import com.example.data.ai.remote.AiContentModerationService
import com.example.data.ai.remote.AuthApiService
import com.example.data.ai.remote.PayPalApiService
import com.example.data.database.ShopDatabase
import com.example.data.database.ShopDao
import com.example.data.repository.ShopRepository
import com.example.core.common.ApplicationScope
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
// F-47..F-50 (§G deletions): all pass-through domain interfaces/usecases and
// the dead AI repository chains were deleted with zero remaining callers
// (ViewModels now inject ShopRepository / AiApiService / PayPalApiService
// directly — shard I updates those call sites). Surviving bindings only:
// ShopRepository (concrete facade used app-wide), NotificationRepository
// (real HTTP-code mapping in RepositoryImpls), DashboardAnalytics (live).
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
    fun provideNotificationRepository(
        shopRepository: ShopRepository,
        aiApiService: AiApiService
    ): com.example.domain.repository.NotificationRepositoryInterface =
        NotificationRepositoryImpl(shopRepository, aiApiService)
    @Provides
    @Singleton
    fun provideDashboardAnalyticsRepository(
        aiApiService: AiApiService
    ): com.example.domain.repository.ai.IDashboardAnalyticsRepository =
        com.example.data.ai.repository.DashboardAnalyticsRepositoryImpl(aiApiService)
}
