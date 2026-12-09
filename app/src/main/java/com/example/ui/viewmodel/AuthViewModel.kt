package com.example.ui.viewmodel
import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import com.example.core.security.SecureStorage
import com.example.core.security.StorageKeys
import com.example.data.repository.LoginResult
import com.example.data.repository.ShopRepository
import com.example.data.repository.SignupResult
import com.example.domain.repository.AuthRepositoryInterface
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import javax.inject.Inject
@HiltViewModel
class AuthViewModel @Inject constructor(
    application: Application,
    private val authRepository: AuthRepositoryInterface,
    private val shopRepository: ShopRepository,
    private val secureStorage: SecureStorage
) : AndroidViewModel(application) {
    private val _loginResult = MutableStateFlow<LoginResult?>(null)
    val loginResult: StateFlow<LoginResult?> = _loginResult.asStateFlow()
    private val _signupResult = MutableStateFlow<SignupResult?>(null)
    val signupResult: StateFlow<SignupResult?> = _signupResult.asStateFlow()
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    private val _otpSent = MutableStateFlow<String?>(null)
    val otpSent: StateFlow<String?> = _otpSent.asStateFlow()
    private var _verificationCode = ""
    private val _isDarkTheme = MutableStateFlow(
        secureStorage.getBoolean(StorageKeys.IS_DARK_THEME, systemPrefersDark())
    )
    private fun systemPrefersDark(): Boolean = try {
        val res = android.content.res.Resources.getSystem()
        val id = res.getIdentifier("config_darkMode", "integer", "android")
        id > 0 && res.getInteger(id) == 1
    } catch (_: Exception) {
        false
    }
    val isDarkTheme: StateFlow<Boolean> = _isDarkTheme.asStateFlow()
    private val _appLanguage = MutableStateFlow(
        AppLanguage.entries.find { it.code == secureStorage.getString(StorageKeys.LANG_CODE, null) } ?: AppLanguage.ARABIC
    )
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()
    private val _isPremium = MutableStateFlow(false)
    val isPremium: StateFlow<Boolean> = _isPremium.asStateFlow()
    val currentUser = shopRepository.currentUser
    init {
        viewModelScope.launch {
            val user = shopRepository.currentUser.value
            if (user != null) {
                val premiumStatus = shopRepository.checkPremiumStatus(user.id)
                _isPremium.value = premiumStatus
            }
        }
    }
    fun toggleDarkTheme(isDark: Boolean) {
        _isDarkTheme.value = isDark
        secureStorage.putBoolean(StorageKeys.IS_DARK_THEME, isDark)
    }
    fun setLanguage(language: AppLanguage) {
        _appLanguage.value = language
        secureStorage.putString(StorageKeys.LANG_CODE, language.code)
    }
    @Deprecated("Premium activation is server-authoritative; use the payment repository and refresh status.")
    fun activatePremium(@Suppress("UNUSED_PARAMETER") planId: String) {
        viewModelScope.launch {
            _isPremium.value = shopRepository.checkPremiumStatus(currentUser.value?.id.orEmpty())
        }
    }
    private val _subscriptionPlan = MutableStateFlow(secureStorage.getString(StorageKeys.SUBSCRIPTION_PLAN, "") ?: "")
    val subscriptionPlan: StateFlow<String> = _subscriptionPlan.asStateFlow()
    fun refreshPremiumStatus() {
        val userId = currentUser.value?.id ?: return
        viewModelScope.launch {
            try {
                val active = shopRepository.checkPremiumStatus(userId)
                _isPremium.value = active
                if (!active) _subscriptionPlan.value = ""
            } catch (_: Exception) {
            }
        }
    }
    fun loginWithEmail(email: String, password: String) {
        if (_isLoading.value) return // single-flight: parallel attempts race _loginResult
        _isLoading.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                val result = authRepository.performEmailPasswordLogin(email, password)
                _loginResult.value = result
                if (result != LoginResult.SUCCESS) {
                    val lang = _appLanguage.value
                    _error.value = when (result) {
                        LoginResult.INVALID_GMAIL -> Localization.getString("error_invalid_email", lang)
                        LoginResult.USER_NOT_FOUND -> Localization.getString("error_user_not_found", lang)
                        LoginResult.WRONG_PASSWORD -> Localization.getString("error_wrong_password", lang)
                        LoginResult.GOOGLE_ACCOUNT -> Localization.getString("error_google_account", lang)
                        // No localized key yet: show the real reason instead of
                        // the generic "network error" the old mapping produced.
                        LoginResult.ACCOUNT_SUSPENDED -> "تم إيقاف حسابك، تواصل مع الدعم"
                        LoginResult.TOO_MANY_REQUESTS -> "محاولات كثيرة، حاول بعد دقيقة"
                        else -> Localization.getString("error_network", lang)
                    }
                } else {
                    com.example.data.calls.CallSignaling.start()
                    registerPushTokenForCurrentUser()
                    refreshPremiumStatus()
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                _error.value = Localization.getString("error_network", _appLanguage.value)
            } finally {
                _isLoading.value = false
            }
        }
    }

    private fun registerPushTokenForCurrentUser() {
        // The old addOnCompleteListener could launch on viewModelScope after
        // the ViewModel was cleared. `await()` keeps token lookup and backend
        // registration inside this one coroutine, so both are cancelled with
        // the ViewModel and no callback can outlive it.
        viewModelScope.launch {
            try {
                val token = com.google.firebase.messaging.FirebaseMessaging.getInstance().token.await()
                if (!token.isNullOrBlank()) {
                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.example.data.calls.CallRepository.registerPushToken(token)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort: push registration failure must not alter the
                // login result the UI observes.
            }
        }
    }
    fun googleSignIn(idToken: String, email: String, name: String, avatarUrl: String) {
        if (_isLoading.value) return
        _isLoading.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                val ok = shopRepository.performGoogleLogin(idToken, email, name, avatarUrl)
                if (ok) {
                    _loginResult.value = LoginResult.SUCCESS
                    com.example.data.calls.CallSignaling.start()
                    registerPushTokenForCurrentUser()
                    refreshPremiumStatus()
                } else {
                    // A failed attempt must not leave a previous SUCCESS in the
                    // result flow: the login screen navigates on every SUCCESS
                    // emission, so a stale value would hide this error.
                    _loginResult.value = null
                    _error.value = Localization.getString("error_login", _appLanguage.value)
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                _loginResult.value = null
                _error.value = Localization.getString("error_network", _appLanguage.value)
            } finally {
                _isLoading.value = false
            }
        }
    }
    fun facebookSignIn(firebaseIdToken: String) {
        if (_isLoading.value) return
        _isLoading.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                val ok = shopRepository.performFacebookLogin(firebaseIdToken)
                if (ok) {
                    _loginResult.value = LoginResult.SUCCESS
                    com.example.data.calls.CallSignaling.start()
                    registerPushTokenForCurrentUser()
                    refreshPremiumStatus()
                } else {
                    _loginResult.value = null
                    _error.value = Localization.getString("error_login", _appLanguage.value)
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                _loginResult.value = null
                _error.value = Localization.getString("error_network", _appLanguage.value)
            } finally {
                _isLoading.value = false
            }
        }
    }
    fun signupWithEmail(email: String, name: String, phone: String, password: String) {
        if (_isLoading.value) return
        _isLoading.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                val result = authRepository.performEmailPasswordSignup(email, name, phone, password)
                _signupResult.value = result
                if (result != SignupResult.SUCCESS) {
                    val lang = _appLanguage.value
                    _error.value = when (result) {
                        SignupResult.INVALID_GMAIL -> Localization.getString("error_invalid_email", lang)
                        SignupResult.ALREADY_EXISTS -> Localization.getString("error_already_exists", lang)
                        SignupResult.WEAK_PASSWORD -> Localization.getString("error_weak_password", lang)
                            .takeIf { it != "error_weak_password" }
                            ?: "كلمة المرور قصيرة (8 أحرف على الأقل)"
                        else -> Localization.getString("error_network", lang)
                    }
                } else {
                    com.example.data.calls.CallSignaling.start()
                    registerPushTokenForCurrentUser()
                    refreshPremiumStatus()
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                _error.value = Localization.getString("error_network", _appLanguage.value)
            } finally {
                _isLoading.value = false
            }
        }
    }
    fun isValidEmail(email: String): Boolean = authRepository.isValidEmail(email)
    fun checkEmailExists(email: String) {
        viewModelScope.launch {
            _otpSent.value = if (authRepository.checkEmailExists(email)) email else null
        }
    }
    private val _passwordResetResult = MutableStateFlow<Boolean?>(null)
    val passwordResetResult: StateFlow<Boolean?> = _passwordResetResult.asStateFlow()
    private val _passwordResetVerified = MutableStateFlow<Boolean?>(null)
    val passwordResetVerified: StateFlow<Boolean?> = _passwordResetVerified.asStateFlow()
    private val _passwordUpdateResult = MutableStateFlow<Boolean?>(null)
    val passwordUpdateResult: StateFlow<Boolean?> = _passwordUpdateResult.asStateFlow()
    fun requestPasswordReset(email: String) {
        _passwordResetResult.value = null
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val sent = authRepository.requestPasswordReset(email)
                _otpSent.value = if (sent) email else null
                _passwordResetResult.value = sent
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                _error.value = e.message
                _passwordResetResult.value = false
            } finally {
                _isLoading.value = false
            }
        }
    }
    // Suspend + Boolean result: the old fire-and-forget launch returned
    // instantly, so the phone path in ForgotPasswordFlow advanced to step 3
    // unconditionally (even when the backend rejected the code). Callers in
    // a coroutine can now branch on the verdict; the flow is still updated
    // for effect-driven callers.
    suspend fun verifyPasswordReset(email: String, code: String): Boolean {
        _passwordResetVerified.value = null
        _isLoading.value = true
        try {
            val valid = authRepository.verifyPasswordReset(email, code)
            if (valid) _verificationCode = code
            _passwordResetVerified.value = valid
            return valid
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            _error.value = e.message
            _passwordResetVerified.value = false
            return false
        } finally {
            _isLoading.value = false
        }
    }
    fun updatePassword(email: String, newPassword: String) {
        _passwordUpdateResult.value = null
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val success = authRepository.updatePassword(email, _verificationCode, newPassword)
                if (success) _verificationCode = ""
                _passwordUpdateResult.value = success
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                _error.value = e.message
                _passwordUpdateResult.value = false
            } finally {
                _isLoading.value = false
            }
        }
    }
    fun logout() {
        _loginResult.value = null
        _signupResult.value = null
        _error.value = null
        _otpSent.value = null
        _passwordResetResult.value = null
        _passwordResetVerified.value = null
        _passwordUpdateResult.value = null
        _isPremium.value = false
        com.example.data.calls.CallSignaling.stop()
        authRepository.logout()
    }
    private val _accountDeleted = MutableStateFlow<Boolean?>(null)
    val accountDeleted: StateFlow<Boolean?> = _accountDeleted.asStateFlow()
    fun deleteAccount(password: String? = null) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val deleted = shopRepository.deleteAccount(password)
                _accountDeleted.value = deleted
                if (deleted) {
                    com.example.data.calls.CallSignaling.stop()
                    _loginResult.value = null
                    _signupResult.value = null
                    _error.value = null
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                _error.value = e.message
                _accountDeleted.value = false
            } finally {
                _isLoading.value = false
            }
        }
    }
    fun clearResults() {
        _loginResult.value = null
        _signupResult.value = null
        _error.value = null
        _otpSent.value = null
        // Sticky reset outcomes made re-entering ForgotPassword jump
        // straight to step 3 / auto-login with an empty password.
        _passwordResetResult.value = null
        _passwordResetVerified.value = null
        _passwordUpdateResult.value = null
    }
    suspend fun activateProfessionalMode(
        storeName: String,
        storeDescription: String,
        storeAddress: String,
        avatarUri: String,
        coverUri: String
    ): Result<com.example.data.database.MerchantEntity> {
        return shopRepository.activateProfessionalMode(
            storeName = storeName,
            storeDescription = storeDescription,
            storeAddress = storeAddress,
            avatarUri = avatarUri,
            coverUri = coverUri
        )
    }
}
