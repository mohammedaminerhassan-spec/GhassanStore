package com.example.data.repository

import com.example.core.di.MerchantRepositoryImpl
import com.example.core.di.ReelRepositoryImpl
import com.example.core.domain.Result
import com.example.data.database.MerchantEntity
import com.example.data.database.ReelEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class ReelRepositoryImplTest {

    @Mock
    lateinit var shopRepository: ShopRepository

    @Mock
    lateinit var engagementRepository: com.example.data.repository.EngagementRepository

    lateinit var repository: ReelRepositoryImpl

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        // P0 FIX: constructor requires (shopRepository, engagementRepository) —
        // single-arg construction never compiled.
        repository = ReelRepositoryImpl(shopRepository, engagementRepository)
    }

    @Test
    fun `getAllReels - returns reels from shopRepository`() = runTest {
        val reels = listOf(
            ReelEntity(
                id = "1",
                productId = "p1",
                videoUri = "video.mp4",
                thumbnailUri = "",
                audioUri = "",
                description = "Reel 1",
                viewsCount = 100,
                likesCount = 10,
                merchantId = "m1",
                merchantName = "Merchant",
                merchantAvatar = "avatar.jpg"
            )
        )
        whenever(shopRepository.getAllReels()).thenReturn(flow { emit(reels) })

        val result = repository.getAllReels().first()

        Assert.assertEquals(1, result.size)
        Assert.assertEquals("Reel 1", result[0].description)
    }

    @Test
    fun `toggleLike - toggles reel like`() = runTest {
        whenever(engagementRepository.toggleLikedReel("reel_1")).thenReturn(true)
        whenever(engagementRepository.likedReelIds).thenReturn(MutableStateFlow(setOf("reel_1")))

        repository.toggleLike("reel_1", "product_1")

        // P0 FIX: toggleReelLike is 3-arg (reelId, productId, isLikedNow) —
        // 2-arg verify never matched and the test never compiled.
        verify(shopRepository).toggleReelLike("reel_1", "product_1", true)
    }
}

class MerchantRepositoryImplTest {

    @Mock
    lateinit var shopRepository: ShopRepository

    @Mock
    lateinit var authApiService: com.example.data.ai.remote.AuthApiService

    lateinit var repository: MerchantRepositoryImpl

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        repository = MerchantRepositoryImpl(shopRepository, authApiService)
    }

    @Test
    fun `getMerchantProfile - success`() = runTest {
        val merchant = MerchantEntity(
            id = "merch_1",
            name = "Test Merchant",
            phone = "212",
            email = "test@gmail.com",
            avatarUri = "avatar.jpg",
            coverUri = "cover.jpg",
            followersCount = 100,
            productsCount = 10,
            reelsCount = 5
        )
        whenever(shopRepository.getMerchantProfile("merch_1")).thenReturn(merchant)

        val result = repository.getMerchantProfile("merch_1")

        Assert.assertTrue(result is Result.Success)
        Assert.assertEquals("Test Merchant", (result as Result.Success).data.name)
    }

    @Test
    fun `getMerchantProfile - not found returns error`() = runTest {
        whenever(shopRepository.getMerchantProfile("missing")).thenReturn(null)

        val result = repository.getMerchantProfile("missing")

        Assert.assertTrue(result is Result.Error)
    }

    @Test
    fun `updateProfile - success`() = runTest {
        val merchant = MerchantEntity(
            id = "merch_1",
            name = "Updated",
            phone = "212",
            email = "test@gmail.com",
            avatarUri = "avatar.jpg",
            coverUri = "cover.jpg"
        )
        whenever(shopRepository.currentUser).thenReturn(MutableStateFlow<MerchantEntity?>(merchant))

        val result = repository.updateProfile("Updated", "212", "avatar.jpg", "cover.jpg")

        Assert.assertTrue(result is Result.Success)
    }
}