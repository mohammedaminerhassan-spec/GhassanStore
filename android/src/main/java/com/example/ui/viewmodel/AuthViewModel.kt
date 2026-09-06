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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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

    private val _isDarkTheme = MutableStateFlow(secureStorage.getBoolean(StorageKeys.IS_DARK_THEME, true))
    val isDarkTheme: StateFlow<Boolean> = _isDarkTheme.asStateFlow()

    private val _appLanguage = MutableStateFlow(
        AppLanguage.values().find { it.code == secureStorage.getString(StorageKeys.LANG_CODE, null) } ?: AppLanguage.ARABIC
    )
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()

    private val _isPremium = MutableStateFlow(false)
    val isPremium: StateFlow<Boolean> = _isPremium.asStateFlow()

    val currentUser = shopRepository.currentUser

    init {
        // Check premium status from backend on startup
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

    /**
     * Premium state is server-authoritative.
     * This legacy method intentionally cannot activate premium locally.
     * It only re-reads the authoritative subscription endpoint.
     */
    @Deprecated("Premium activation is server-authoritative; use the payment repository and refresh status.")
    fun activatePremium(@Suppress("UNUSED_PARAMETER") planId: String) {
        viewModelScope.launch {
            _isPremium.value = shopRepository.checkPremiumStatus(currentUser.value?.id.orEmpty())
        }
    }

    private val _subscriptionPlan = MutableStateFlow(secureStorage.getString(StorageKeys.SUBSCRIPTION_PLAN, "") ?: "")
    val subscriptionPlan: StateFlow<String> = _subscriptionPlan.asStateFlow()

    /**
     * Refresh premium state from the backend. SecureStorage is only a cache for
     * rendering, never an authority capable of granting premium access.
     */
    fun refreshPremiumStatus() {
        val userId = currentUser.value?.id ?: return
        viewModelScope.launch {
            try {
                val active = shopRepository.checkPremiumStatus(userId)
                _isPremium.value = active
                if (!active) _subscriptionPlan.value = ""
            } catch (_: Exception) {
                // Keep the last server-derived in-memory value on transient failures.
            }
        }
    }

    fun loginWithEmail(email: String, password: String) {
        _isLoading.value = true
        _error.value = null
        viewModelScope.launch {
            // Root-cause fix: an unexpected throw left _isLoading=true forever.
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
                        else -> Localization.getString("error_network", lang)
                    }
                } else {
                    com.example.data.calls.CallSignaling.start()
                    registerPushTokenForCurrentUser()
                }
            } catch (_: Exception) {
                _error.value = Localization.getString("error_network", _appLanguage.value)
            } finally {
                _isLoading.value = false
            }
        }
    }

    private fun registerPushTokenForCurrentUser() {
        viewModelScope.launch {
            try {
                com.google.firebase.messaging.FirebaseMessaging.getInstance().token
                    .addOnCompleteListener { task ->
                        if (task.isSuccessful) {
                            task.result?.let { token ->
                                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                    com.example.data.calls.CallRepository.registerPushToken(token)
                                }
                            }
                        }
                    }
            } catch (_: Exception) {}
        }
    }

    fun googleSignIn(idToken: String, email: String, name: String, avatarUrl: String) {
        _isLoading.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                val ok = shopRepository.performGoogleLogin(idToken, email, name, avatarUrl)
                if (ok) {
                    _loginResult.value = LoginResult.SUCCESS
                    com.example.data.calls.CallSignaling.start()
                    registerPushTokenForCurrentUser()
                } else {
                    _error.value = Localization.getString("error_login", _appLanguage.value)
                }
            } catch (_: Exception) {
                _error.value = Localization.getString("error_network", _appLanguage.value)
            } finally {
                _isLoading.value = false
            }
        }
    }

    // Facebook login via Firebase Auth (no native FB SDK). The token is a
    // Firebase ID token obtained after FacebookAuthProvider.getCredential +
    // signInWithCredential; ShopRepository forwards it to the backend.
    fun facebookSignIn(firebaseIdToken: String) {
        _isLoading.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                val ok = shopRepository.performFacebookLogin(firebaseIdToken)
                if (ok) {
                    _loginResult.value = LoginResult.SUCCESS
                    com.example.data.calls.CallSignaling.start()
                    registerPushTokenForCurrentUser()
                } else {
                    _error.value = Localization.getString("error_login", _appLanguage.value)
                }
            } catch (_: Exception) {
                _error.value = Localization.getString("error_network", _appLanguage.value)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun signupWithEmail(email: String, name: String, phone: String, password: String) {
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
                }
            } catch (_: Exception) {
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

    suspend fun requestPasswordReset(email: String): Boolean {
        _isLoading.value = true
        return try {
            val sent = authRepository.requestPasswordReset(email)
            _otpSent.value = if (sent) email else null
            sent
        } finally { _isLoading.value = false }
    }

    suspend fun verifyPasswordReset(email: String, code: String): Boolean {
        _isLoading.value = true
        return try {
            val valid = authRepository.verifyPasswordReset(email, code)
            if (valid) _verificationCode = code
            valid
        } finally { _isLoading.value = false }
    }

    suspend fun updatePassword(email: String, newPassword: String): Boolean {
        _isLoading.value = true
        return try {
            val success = authRepository.updatePassword(email, _verificationCode, newPassword)
            if (success) _verificationCode = ""
            success
        } finally { _isLoading.value = false }
    }

    fun logout() {
        com.example.data.calls.CallSignaling.stop()
        authRepository.logout()
    }

    // Deletes the account on the backend then wipes all local data.
    // Returns true only when the backend confirmed the deletion.
    suspend fun deleteAccount(): Boolean {
        _isLoading.value = true
        val deleted = shopRepository.deleteAccount()
        _isLoading.value = false
        if (deleted) {
            com.example.data.calls.CallSignaling.stop()
            _loginResult.value = null
            _signupResult.value = null
            _error.value = null
        }
        return deleted
    }

    fun clearResults() {
        _loginResult.value = null
        _signupResult.value = null
        _error.value = null
        _otpSent.value = null
    }
}
