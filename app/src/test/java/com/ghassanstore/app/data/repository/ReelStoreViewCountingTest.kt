package com.ghassanstore.app.data.repository

import android.content.Context
import com.ghassanstore.app.core.security.SecureStorage
import com.ghassanstore.app.data.ai.dto.OkResponseDto
import com.ghassanstore.app.data.ai.remote.AiApiService
import com.ghassanstore.app.data.database.ShopDao
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response

class ReelStoreViewCountingTest {
    @Mock lateinit var shopDao: ShopDao
    @Mock lateinit var context: Context
    @Mock lateinit var secureStorage: SecureStorage
    @Mock lateinit var api: AiApiService
    @Mock lateinit var session: SessionState
    @Mock lateinit var media: MediaStore

    private lateinit var store: ReelStore

    @Before
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        store = ReelStore(shopDao, context, secureStorage, api, session, media)
    }

    @Test
    fun dedupedServerResponseNeverIncreasesLocalViewCount() = runTest {
        whenever(api.reportReelView("r1")).thenReturn(
            Response.success(OkResponseDto(ok = true, deduped = true, queued = false))
        )

        assertTrue(store.reportReelView("r1"))

        verify(shopDao, never()).incrementReelViews("r1")
        verify(shopDao, never()).updateReelViewsAtLeast("r1", 0)
    }

    @Test
    fun queuedViewUsesAtomicLocalIncrement() = runTest {
        whenever(api.reportReelView("r1")).thenReturn(
            Response.success(OkResponseDto(ok = true, deduped = false, queued = true, durable = true))
        )
        whenever(shopDao.incrementReelViews("r1")).thenReturn(1)

        assertTrue(store.reportReelView("r1"))

        verify(shopDao).incrementReelViews("r1")
        verify(shopDao, never()).updateReelViewsAtLeast("r1", 0)
    }

    @Test
    fun directDatabaseCountOnlyRaisesLocalCountAndDoesNotIncrementTwice() = runTest {
        whenever(api.reportReelView("r1")).thenReturn(
            Response.success(OkResponseDto(ok = true, deduped = false, queued = false, durable = true, viewsCount = 42))
        )
        whenever(shopDao.updateReelViewsAtLeast("r1", 42)).thenReturn(1)

        assertTrue(store.reportReelView("r1"))

        verify(shopDao).updateReelViewsAtLeast("r1", 42)
        verify(shopDao, never()).incrementReelViews("r1")
    }

    @Test
    fun successfulHttpWithNegativeEnvelopeDoesNotMutateLocalCount() = runTest {
        whenever(api.reportReelView("r1")).thenReturn(
            Response.success(OkResponseDto(ok = false, deduped = false, queued = true))
        )

        assertTrue(!store.reportReelView("r1"))

        verify(shopDao, never()).incrementReelViews("r1")
        verify(shopDao, never()).updateReelViewsAtLeast("r1", 0)
    }

    @Test
    fun httpFailureDoesNotMutateLocalCount() = runTest {
        whenever(api.reportReelView("r1")).thenReturn(
            Response.error(503, "{}".toResponseBody("application/json".toMediaType()))
        )

        assertTrue(!store.reportReelView("r1"))

        verify(shopDao, never()).incrementReelViews("r1")
        verify(shopDao, never()).updateReelViewsAtLeast("r1", 0)
    }
}
