package com.example.data.repository

import android.content.Context
import com.example.core.security.SecureStorage
import com.example.core.security.SecureStorageUnavailableException
import com.example.core.security.StorageKeys
import com.example.data.ai.remote.AuthApiService
import com.example.data.ai.remote.LoginResponseDto
import com.example.data.ai.remote.TokenStore
import com.example.data.database.ShopDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuthStoreSessionPersistenceTest {
    private val context: Context = mock()
    private val shopDao: ShopDao = mock()
    private val secureStorage: SecureStorage = mock()
    private val api: AuthApiService = mock()
    private val session: SessionState = mock()
    private val scope = CoroutineScope(SupervisorJob())

    private lateinit var store: AuthStore

    private fun jwt(sub: String): String {
        val payload = """{"sub":"$sub"}"""
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(payload.toByteArray(Charsets.UTF_8))
        return "header.$encoded.signature"
    }

    @Before
    fun setUp() {
        TokenStore.bind(secureStorage)
        store = AuthStore(context, shopDao, secureStorage, scope, api, session)
    }

    @After
    fun tearDown() {
        TokenStore.bind(mock())
    }

    @Test
    fun `successful login with missing user still persists token and JWT identity`() = runTest {
        val token = jwt("merchant_42")
        whenever(api.googleLogin(any())).thenReturn(
            Response.success(LoginResponseDto(token = token, refreshToken = "refresh-1", user = null))
        )
        whenever(session.awaitPendingLocalClear()).thenReturn(Unit)

        assertTrue(store.performGoogleLogin("id-token", "user@gmail.com", "User", ""))

        // The old code returned early when user/id/email were all blank, so a
        // SUCCESS was reported while nothing was stored.
        verify(secureStorage, org.mockito.kotlin.atLeastOnce())
            .putString(SecureStorage.KEY_AUTH_TOKEN, token)
        verify(secureStorage, org.mockito.kotlin.atLeastOnce())
            .putString(SecureStorage.KEY_USER_ID, "merchant_42")
        verify(secureStorage).putString(SecureStorage.KEY_REFRESH_TOKEN, "refresh-1")
        verify(session).setCurrentUser(any())
    }

    @Test
    fun `one critical key failure does not skip the remaining session writes`() = runTest {
        val token = jwt("merchant_77")
        whenever(api.googleLogin(any())).thenReturn(
            Response.success(LoginResponseDto(token = token, user = null))
        )
        whenever(secureStorage.putString(SecureStorage.KEY_AUTH_TOKEN, token))
            .thenThrow(SecureStorageUnavailableException("keystore down"))
        whenever(session.awaitPendingLocalClear()).thenReturn(Unit)

        assertTrue(store.performGoogleLogin("id-token", "user@gmail.com", "User", ""))

        verify(secureStorage, org.mockito.kotlin.atLeastOnce())
            .putString(SecureStorage.KEY_USER_ID, "merchant_77")
        // applySession no longer writes blank profile fields (they would
        // erase a stored profile on a partial user object); the email that
        // lands here is persistUserSession's id fallback for the blank
        // merchant email — proving later writes still ran after the throw.
        verify(secureStorage).putString(StorageKeys.LOGGED_IN_EMAIL, "merchant_77")
        verify(session).setCurrentUser(any())
    }

    @Test
    fun `stable fallback identity derives from token when JWT has no subject`() = runTest {
        val token = "not-a-jwt"
        whenever(api.googleLogin(any())).thenReturn(
            Response.success(LoginResponseDto(token = token, user = null))
        )
        whenever(session.awaitPendingLocalClear()).thenReturn(Unit)

        assertTrue(store.performGoogleLogin("id-token", "user@gmail.com", "User", ""))

        val captor = org.mockito.kotlin.argumentCaptor<String>()
        verify(secureStorage, org.mockito.kotlin.atLeast(2)).putString(
            org.mockito.kotlin.eq(SecureStorage.KEY_USER_ID),
            captor.capture()
        )
        assertEquals("token_" + token.hashCode().toUInt().toString(16), captor.allValues.first())
    }
}
