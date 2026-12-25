package com.ghassanstore.app.core.di
import android.content.Context
import com.ghassanstore.app.core.security.SecureStorage
import com.ghassanstore.app.data.ai.remote.AiApiService
import com.ghassanstore.app.data.ai.remote.AuthApiService
import com.ghassanstore.app.data.ai.remote.PayPalApiService
import com.ghassanstore.app.data.database.ShopDatabase
import com.ghassanstore.app.data.database.ShopDao
import com.ghassanstore.app.data.repository.ShopRepository
import com.ghassanstore.app.core.common.ApplicationScope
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
    fun provideShopRepository(
        @ApplicationContext context: Context,
        shopDao: ShopDao,
        secureStorage: SecureStorage,
        @ApplicationScope appScope: CoroutineScope,
        aiApiService: AiApiService,
        @StorageClient storageClient: okhttp3.OkHttpClient,
        authApiService: AuthApiService,
        payPalService: PayPalApiService,
        chatWsClient: com.ghassanstore.app.data.websocket.ChatWebSocketClient,
        draftRepository: com.ghassanstore.app.data.repository.DraftRepository,
        engagementRepository: com.ghassanstore.app.data.repository.EngagementRepository,
        ordersRepository: com.ghassanstore.app.data.repository.OrdersRepository,
        @javax.inject.Named("refresh_client") refreshClient: okhttp3.OkHttpClient
    ): ShopRepository = ShopRepository(context, shopDao, secureStorage, appScope, aiApiService, storageClient, authApiService, payPalService, chatWsClient, draftRepository, engagementRepository, ordersRepository, refreshClient)
    @Provides
    @Singleton
    fun provideNotificationRepository(
        shopRepository: ShopRepository,
        aiApiService: AiApiService
    ): com.ghassanstore.app.domain.repository.NotificationRepositoryInterface =
        NotificationRepositoryImpl(shopRepository, aiApiService)
    @Provides
    @Singleton
    fun provideDashboardAnalyticsRepository(
        aiApiService: AiApiService
    ): com.ghassanstore.app.domain.repository.ai.IDashboardAnalyticsRepository =
        com.ghassanstore.app.data.ai.repository.DashboardAnalyticsRepositoryImpl(aiApiService)
}
