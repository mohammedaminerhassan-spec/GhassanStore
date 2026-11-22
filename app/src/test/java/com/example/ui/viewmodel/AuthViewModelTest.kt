package com.example.ui.viewmodel
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import com.example.core.security.SecureStorage
import com.example.data.repository.LoginResult
import com.example.data.repository.ShopRepository
import com.example.data.repository.SignupResult
import com.example.domain.repository.AuthRepositoryInterface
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
    private val authRepository: AuthRepositoryInterface = mock()
    private val shopRepository: ShopRepository = mock()
    private val secureStorage: SecureStorage = mock()
    private lateinit var viewModel: AuthViewModel
    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        whenever(shopRepository.currentUser).thenReturn(MutableStateFlow(null))
        viewModel = AuthViewModel(
            ApplicationProvider.getApplicationContext(),
            authRepository,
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
        whenever(authRepository.performEmailPasswordLogin("test@gmail.com", "password123"))
            .thenReturn(LoginResult.SUCCESS)
        viewModel.loginWithEmail("test@gmail.com", "password123")
        assert(viewModel.loginResult.value == LoginResult.SUCCESS)
        assert(viewModel.error.value == null)
        verify(authRepository).performEmailPasswordLogin("test@gmail.com", "password123")
    }
    @Test
    fun `loginWithEmail - invalid Gmail sets error`() = runTest {
        whenever(authRepository.performEmailPasswordLogin("test@yahoo.com", "password123"))
            .thenReturn(LoginResult.INVALID_GMAIL)
        viewModel.loginWithEmail("test@yahoo.com", "password123")
        assert(viewModel.loginResult.value == LoginResult.INVALID_GMAIL)
        assert(viewModel.error.value != null)
    }
    @Test
    fun `signupWithEmail - success`() = runTest {
        whenever(authRepository.performEmailPasswordSignup("new@gmail.com", "Name", "+212600000000", "password123"))
            .thenReturn(SignupResult.SUCCESS)
        viewModel.signupWithEmail("new@gmail.com", "Name", "+212600000000", "password123")
        assert(viewModel.signupResult.value == SignupResult.SUCCESS)
        assert(viewModel.error.value == null)
    }
    @Test
    fun `isValidEmail - delegates to repository`() {
        whenever(authRepository.isValidEmail("test@gmail.com")).thenReturn(true)
        assert(viewModel.isValidEmail("test@gmail.com"))
    }
    @Test
    fun `requestPasswordReset - success sets otpSent`() = runTest {
        whenever(authRepository.requestPasswordReset("test@gmail.com")).thenReturn(true)
        viewModel.requestPasswordReset("test@gmail.com")
        assert(viewModel.otpSent.value == "test@gmail.com")
        assert(viewModel.passwordResetResult.value == true)
        verify(authRepository).requestPasswordReset("test@gmail.com")
    }
    @Test
    fun `requestPasswordReset - failure keeps otpSent null`() = runTest {
        whenever(authRepository.requestPasswordReset("unknown@gmail.com")).thenReturn(false)
        viewModel.requestPasswordReset("unknown@gmail.com")
        assert(viewModel.otpSent.value == null)
        assert(viewModel.passwordResetResult.value == false)
    }
    @Test
    fun `logout - calls repository`() {
        viewModel.logout()
        verify(authRepository).logout()
    }
    @Test
    fun `failed Google sign-in clears stale success and shows localized error`() = runTest {
        whenever(authRepository.performEmailPasswordLogin("old@gmail.com", "password123"))
            .thenReturn(LoginResult.SUCCESS)
        viewModel.loginWithEmail("old@gmail.com", "password123")
        assert(viewModel.loginResult.value == LoginResult.SUCCESS)

        whenever(shopRepository.performGoogleLogin("id-token", "g@gmail.com", "G", ""))
            .thenReturn(false)
        viewModel.googleSignIn("id-token", "g@gmail.com", "G", "")

        assert(viewModel.loginResult.value == null)
        assert(viewModel.error.value == com.example.core.localization.Localization.getString(
            "error_login", com.example.core.localization.AppLanguage.ARABIC
        ))
    }

    @Test
    fun `failed Facebook sign-in clears stale success`() = runTest {
        whenever(authRepository.performEmailPasswordLogin("old@gmail.com", "password123"))
            .thenReturn(LoginResult.SUCCESS)
        viewModel.loginWithEmail("old@gmail.com", "password123")

        whenever(shopRepository.performFacebookLogin("fb-token")).thenReturn(false)
        viewModel.facebookSignIn("fb-token")

        assert(viewModel.loginResult.value == null)
        assert(viewModel.error.value != null)
    }

    @Test
    fun `clearResults - resets all states`() = runTest {
        whenever(authRepository.performEmailPasswordLogin("test@yahoo.com", "password123"))
            .thenReturn(LoginResult.INVALID_GMAIL)
        viewModel.loginWithEmail("test@yahoo.com", "password123")
        viewModel.clearResults()
        assert(viewModel.loginResult.value == null)
        assert(viewModel.signupResult.value == null)
        assert(viewModel.error.value == null)
        assert(viewModel.otpSent.value == null)
    }
}
