package com.ghassanstore.app.ui.viewmodel
import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ghassanstore.app.core.localization.AppLanguage
import com.ghassanstore.app.core.localization.Localization
import com.ghassanstore.app.core.security.SecureStorage
import com.ghassanstore.app.core.security.StorageKeys
import com.ghassanstore.app.data.repository.LoginResult
import com.ghassanstore.app.data.repository.ShopRepository
import com.ghassanstore.app.data.repository.SignupResult
import com.ghassanstore.app.data.ai.remote.AuthApiService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import javax.inject.Inject
import com.ghassanstore.app.ui.state.userErrorString
@HiltViewModel
class AuthViewModel @Inject constructor(
    application: Application,
    private val savedStateHandle: androidx.lifecycle.SavedStateHandle,
    private val authApiService: AuthApiService,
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
    private var _verificationCode: String
        get() = savedStateHandle.get<String>("reset_verification_code").orEmpty()
        set(value) { savedStateHandle["reset_verification_code"] = value }
    private val _isDarkTheme = MutableStateFlow(
        secureStorage.getBoolean(StorageKeys.IS_DARK_THEME, systemPrefersDark())
    )
    private fun systemPrefersDark(): Boolean = try {
        val mode = getApplication<Application>().resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK
        mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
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
    val sessionResolved = shopRepository.sessionResolved
    init {
        // SecureStorage reads on the main thread can miss the in-memory cache
        // and return defaults; reload the stored theme/language off-main.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val storedDark = secureStorage.getBoolean(StorageKeys.IS_DARK_THEME, _isDarkTheme.value)
                if (storedDark != _isDarkTheme.value) _isDarkTheme.value = storedDark
                val storedLang = AppLanguage.entries.find {
                    it.code == secureStorage.getString(StorageKeys.LANG_CODE, null)
                }
                if (storedLang != null && storedLang != _appLanguage.value) {
                    _appLanguage.value = storedLang
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
            }
        }
        viewModelScope.launch {
            var lastPremiumCheckedId: String? = null
            shopRepository.currentUser.collect { user ->
                if (user == null) {
                    lastPremiumCheckedId = null
                    _isPremium.value = false
                } else if (user.id != lastPremiumCheckedId) {
                    lastPremiumCheckedId = user.id
                    _isPremium.value = try {
                        shopRepository.checkPremiumStatus(user.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                }
            }
        }
    }
    private fun onAuthSuccess() {
        registerPushTokenForCurrentUser()
        refreshPremiumStatus()
    }
    fun toggleDarkTheme(isDark: Boolean) {
        _isDarkTheme.value = isDark
        secureStorage.putBoolean(StorageKeys.IS_DARK_THEME, isDark)
    }
    fun setLanguage(language: AppLanguage) {
        _appLanguage.value = language
        secureStorage.putString(StorageKeys.LANG_CODE, language.code)
    }
    fun refreshPremiumStatus() {
        val userId = currentUser.value?.id ?: return
        viewModelScope.launch {
            try {
                val active = shopRepository.checkPremiumStatus(userId)
                _isPremium.value = active
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }
    fun loginWithEmail(email: String, password: String) {
        if (_isLoading.value) return
        _isLoading.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                val result = shopRepository.performEmailPasswordLogin(email, password)
                _loginResult.value = result
                if (result != LoginResult.SUCCESS) {
                    val lang = _appLanguage.value
                    _error.value = when (result) {
                        LoginResult.INVALID_GMAIL -> Localization.getString("error_invalid_email", lang)
                        LoginResult.USER_NOT_FOUND -> Localization.getString("error_user_not_found", lang)
                        LoginResult.WRONG_PASSWORD -> Localization.getString("error_wrong_password", lang)
                        LoginResult.GOOGLE_ACCOUNT -> Localization.getString("error_google_account", lang)
                        LoginResult.ACCOUNT_SUSPENDED -> "تم إيقاف حسابك، تواصل مع الدعم"
                        LoginResult.TOO_MANY_REQUESTS -> "محاولات كثيرة، حاول بعد دقيقة"
                        else -> Localization.getString("error_network", lang)
                    }
                } else {
                    onAuthSuccess()
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                _error.value = Localization.getString("error_network", _appLanguage.value)
            } finally {
                _isLoading.value = false
            }
        }
    }

    private fun registerPushTokenForCurrentUser() {
        viewModelScope.launch {
            try {
                val token = com.google.firebase.messaging.FirebaseMessaging.getInstance().token.await()
                if (!token.isNullOrBlank()) {
                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.ghassanstore.app.data.push.PushRegistrar.registerPushToken(token)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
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
                    onAuthSuccess()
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
    fun facebookSignIn(firebaseIdToken: String) {
        if (_isLoading.value) return
        _isLoading.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                val ok = shopRepository.performFacebookLogin(firebaseIdToken)
                if (ok) {
                    _loginResult.value = LoginResult.SUCCESS
                    onAuthSuccess()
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
                val result = shopRepository.performEmailPasswordSignup(email, name, phone, password)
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
                    onAuthSuccess()
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                _error.value = Localization.getString("error_network", _appLanguage.value)
            } finally {
                _isLoading.value = false
            }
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
                val sent = shopRepository.requestPasswordResetByEmail(email)
                _otpSent.value = if (sent) email else null
                _passwordResetResult.value = sent
                if (!sent) _error.value = Localization.getString("error_network", _appLanguage.value)
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                _error.value = userErrorString(e)
                _passwordResetResult.value = false
            } finally {
                _isLoading.value = false
            }
        }
    }
    suspend fun verifyPasswordReset(email: String, code: String): Boolean {
        _passwordResetVerified.value = null
        _isLoading.value = true
        try {
            val valid = shopRepository.verifyPasswordResetCode(email, code)
            if (valid) _verificationCode = code
            _passwordResetVerified.value = valid
            if (!valid) _error.value = Localization.getString("verification_failed", _appLanguage.value)
            return valid
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            _error.value = userErrorString(e)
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
                val success = authApiService.resetPassword(
                    com.ghassanstore.app.data.ai.remote.ResetPasswordRequestDto(email, _verificationCode, newPassword)
                ).isSuccessful
                if (success) _verificationCode = ""
                _passwordUpdateResult.value = success
                if (!success) _error.value = Localization.getString("verification_failed", _appLanguage.value)
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                _error.value = userErrorString(e)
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
        _verificationCode = ""
        _otpSent.value = null
        _passwordResetResult.value = null
        _passwordResetVerified.value = null
        _passwordUpdateResult.value = null
        _isPremium.value = false
        _accountDeleted.value = null
        shopRepository.logout()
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
                    _loginResult.value = null
                    _signupResult.value = null
                    _error.value = null
                    _verificationCode = ""
                    _otpSent.value = null
                    _passwordResetResult.value = null
                    _passwordResetVerified.value = null
                    _passwordUpdateResult.value = null
                    _isPremium.value = false
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                _error.value = userErrorString(e)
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
    ): Result<com.ghassanstore.app.data.database.MerchantEntity> {
        return shopRepository.activateProfessionalMode(
            storeName = storeName,
            storeDescription = storeDescription,
            storeAddress = storeAddress,
            avatarUri = avatarUri,
            coverUri = coverUri
        )
    }
    fun deactivateProfessionalMode(onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = try {
                shopRepository.deactivateProfessionalMode().isSuccess
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            onDone(ok)
        }
    }
}
