package com.ghassanstore.app.core.security

import com.ghassanstore.app.core.security.SecureStorage
import com.ghassanstore.app.core.security.SecureStorageUnavailableException
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TokenStoreTest {
    @After
    fun tearDown() {
        TokenStore.bind(mock())
    }

    @Test
    fun `setToken survives an unavailable secure store`() {
        val storage: SecureStorage = mock()
        whenever(storage.putString(SecureStorage.KEY_AUTH_TOKEN, "token-1"))
            .thenThrow(SecureStorageUnavailableException("keystore unavailable"))
        TokenStore.bind(storage)

        val thrown = runCatching { TokenStore.setToken("token-1") }.exceptionOrNull()

        assert(thrown == null)
    }

    @Test
    fun `setToken persists when the secure store is healthy`() {
        val storage: SecureStorage = mock()
        TokenStore.bind(storage)

        TokenStore.setToken("token-2")

        org.mockito.kotlin.verify(storage).putString(SecureStorage.KEY_AUTH_TOKEN, "token-2")
    }
}
