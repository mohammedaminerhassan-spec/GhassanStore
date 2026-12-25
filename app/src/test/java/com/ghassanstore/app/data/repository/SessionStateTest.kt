package com.ghassanstore.app.data.repository

import androidx.test.core.app.ApplicationProvider
import com.ghassanstore.app.core.security.SecureStorage
import com.ghassanstore.app.core.security.StorageKeys
import com.ghassanstore.app.data.database.ShopDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SessionStateTest {

    private fun validAccessToken(): String {
        val expiresAt = System.currentTimeMillis() / 1000L + 3600L
        val payload = """{"exp":$expiresAt}"""
        val encodedPayload = android.util.Base64.encodeToString(
            payload.toByteArray(Charsets.UTF_8),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP
        )
        return "e30.$encodedPayload.signature"
    }

    private fun newSession(storage: SecureStorage): SessionState = SessionState(
        context = ApplicationProvider.getApplicationContext(),
        shopDao = mock<ShopDao>(),
        secureStorage = storage,
        appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        draftRepository = mock(),
        engagementRepository = mock(),
        ordersRepository = mock(),
        chatWsClient = null
    )

    @Test
    fun `restore keeps the session when the stored name is empty`() {
        val storage: SecureStorage = mock()
        whenever(storage.getString(SecureStorage.KEY_AUTH_TOKEN, null)).thenReturn(validAccessToken())
        whenever(storage.getString(SecureStorage.KEY_USER_ID, null)).thenReturn("user-1")
        whenever(storage.getString(StorageKeys.LOGGED_IN_EMAIL, null)).thenReturn("merchant@example.com")
        whenever(storage.getString(StorageKeys.LOGGED_IN_NAME, null)).thenReturn("")

        val session = newSession(storage)
        session.restoreSession()

        val user = session.currentUser.value
        assert(user != null)
        assert(user!!.id == "user-1")
        assert(user.name == "merchant@example.com")
    }

    @Test
    fun `restore does not invent a session without a token`() {
        val storage: SecureStorage = mock()
        whenever(storage.getString(SecureStorage.KEY_AUTH_TOKEN, null)).thenReturn(null)
        whenever(storage.getString(SecureStorage.KEY_USER_ID, null)).thenReturn("user-1")

        val session = newSession(storage)
        session.restoreSession()

        assert(session.currentUser.value == null)
    }
}
