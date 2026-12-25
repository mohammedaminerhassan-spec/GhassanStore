package com.ghassanstore.app.ui.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.ghassanstore.app.core.localization.AppLanguage
import com.ghassanstore.app.core.localization.Localization
import com.ghassanstore.app.core.security.SecureStorage
import com.ghassanstore.app.data.ai.remote.AuthApiService
import com.ghassanstore.app.data.repository.LoginResult
import com.ghassanstore.app.data.repository.ShopRepository
import com.ghassanstore.app.data.repository.SignupResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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
class AuthViewModelTest {
    @get:Rule
    var instantExecutorRule = InstantTaskExecutorRule()
    private val dispatcher = UnconfinedTestDispatcher()
    private val api: AuthApiService = mock()
    private val shopRepository: ShopRepository = mock()
    private val secureStorage: SecureStorage = mock()
    private lateinit var viewModel: AuthViewModel

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        whenever(shopRepository.currentUser).thenReturn(MutableStateFlow(null))
        whenever(shopRepository.sessionResolved).thenReturn(MutableStateFlow(true))
        whenever(secureStorage.getBoolean(org.mockito.kotlin.any(), org.mockito.kotlin.any())).thenReturn(false)
        whenever(secureStorage.getString(org.mockito.kotlin.any(), org.mockito.kotlin.anyOrNull())).thenReturn(null)
        viewModel = AuthViewModel(
            ApplicationProvider.getApplicationContext(),
            SavedStateHandle(),
            api,
            shopRepository,
            secureStorage
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `loginWithEmail - success`() = runTest {
        whenever(shopRepository.performEmailPasswordLogin("test@gmail.com", "password123"))
            .thenReturn(LoginResult.SUCCESS)
        viewModel.loginWithEmail("test@gmail.com", "password123")
        assert(viewModel.loginResult.value == LoginResult.SUCCESS)
        assert(viewModel.error.value == null)
        verify(shopRepository).performEmailPasswordLogin("test@gmail.com", "password123")
    }

    @Test
    fun `loginWithEmail - wrong password sets localized error`() = runTest {
        whenever(shopRepository.performEmailPasswordLogin("test@gmail.com", "wrong"))
            .thenReturn(LoginResult.WRONG_PASSWORD)
        viewModel.loginWithEmail("test@gmail.com", "wrong")
        assert(viewModel.loginResult.value == LoginResult.WRONG_PASSWORD)
        assert(viewModel.error.value == Localization.getString("error_wrong_password", AppLanguage.ARABIC))
    }

    @Test
    fun `signupWithEmail - success`() = runTest {
        whenever(
            shopRepository.performEmailPasswordSignup(
                "new@gmail.com", "Name", "+212600000000", "password123"
            )
        ).thenReturn(SignupResult.SUCCESS)
        viewModel.signupWithEmail("new@gmail.com", "Name", "+212600000000", "password123")
        assert(viewModel.signupResult.value == SignupResult.SUCCESS)
        assert(viewModel.error.value == null)
    }

    @Test
    fun `requestPasswordReset - success sets otpSent`() = runTest {
        whenever(shopRepository.requestPasswordResetByEmail("test@gmail.com")).thenReturn(true)
        viewModel.requestPasswordReset("test@gmail.com")
        assert(viewModel.otpSent.value == "test@gmail.com")
        assert(viewModel.passwordResetResult.value == true)
        verify(shopRepository).requestPasswordResetByEmail("test@gmail.com")
    }

    @Test
    fun `requestPasswordReset - failure keeps otpSent null`() = runTest {
        whenever(shopRepository.requestPasswordResetByEmail("unknown@gmail.com")).thenReturn(false)
        viewModel.requestPasswordReset("unknown@gmail.com")
        assert(viewModel.otpSent.value == null)
        assert(viewModel.passwordResetResult.value == false)
    }

    @Test
    fun `failed Google sign-in clears stale success and shows localized error`() = runTest {
        whenever(shopRepository.performEmailPasswordLogin("old@gmail.com", "password123"))
            .thenReturn(LoginResult.SUCCESS)
        viewModel.loginWithEmail("old@gmail.com", "password123")
        assert(viewModel.loginResult.value == LoginResult.SUCCESS)

        whenever(shopRepository.performGoogleLogin("id-token", "g@gmail.com", "G", ""))
            .thenReturn(false)
        viewModel.googleSignIn("id-token", "g@gmail.com", "G", "")

        assert(viewModel.loginResult.value == null)
        assert(viewModel.error.value == Localization.getString("error_login", AppLanguage.ARABIC))
    }

    @Test
    fun `failed Facebook sign-in clears stale success`() = runTest {
        whenever(shopRepository.performEmailPasswordLogin("old@gmail.com", "password123"))
            .thenReturn(LoginResult.SUCCESS)
        viewModel.loginWithEmail("old@gmail.com", "password123")

        whenever(shopRepository.performFacebookLogin("fb-token")).thenReturn(false)
        viewModel.facebookSignIn("fb-token")

        assert(viewModel.loginResult.value == null)
        assert(viewModel.error.value != null)
    }

    @Test
    fun `logout - delegates to repository and clears results`() {
        viewModel.logout()
        verify(shopRepository).logout()
        assert(viewModel.loginResult.value == null)
        assert(viewModel.signupResult.value == null)
        assert(viewModel.error.value == null)
    }

    @Test
    fun `clearResults - resets all states`() = runTest {
        whenever(shopRepository.performEmailPasswordLogin("test@yahoo.com", "password123"))
            .thenReturn(LoginResult.INVALID_GMAIL)
        viewModel.loginWithEmail("test@yahoo.com", "password123")
        viewModel.clearResults()
        assert(viewModel.loginResult.value == null)
        assert(viewModel.signupResult.value == null)
        assert(viewModel.error.value == null)
        assert(viewModel.otpSent.value == null)
    }
}
