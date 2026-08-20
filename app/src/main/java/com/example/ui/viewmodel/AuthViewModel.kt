package com.example.ui.viewmodel

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import com.example.core.security.SecureStorage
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

    private val _isDarkTheme = MutableStateFlow(secureStorage.getBoolean("is_dark_theme", true))
    val isDarkTheme: StateFlow<Boolean> = _isDarkTheme.asStateFlow()

    private val _appLanguage = MutableStateFlow(
        AppLanguage.values().find { it.code == secureStorage.getString("lang_code", null) } ?: AppLanguage.ARABIC
    )
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()

    private val _isPremium = MutableStateFlow(secureStorage.getBoolean("is_premium", false))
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
        secureStorage.putBoolean("is_dark_theme", isDark)
    }

    fun setLanguage(language: AppLanguage) {
        _appLanguage.value = language
        secureStorage.putString("lang_code", language.code)
    }

    fun activatePremium(planId: String) {
        _isPremium.value = true
        secureStorage.putBoolean("is_premium", true)
        secureStorage.putString("subscription_plan", planId)
    }

    private val _subscriptionPlan = MutableStateFlow(secureStorage.getString("subscription_plan", "") ?: "")
    val subscriptionPlan: StateFlow<String> = _subscriptionPlan.asStateFlow()

    // Sync premium state from SecureStorage (used after subscribing on the subscription screen)
    fun refreshPremiumStatus() {
        _isPremium.value = secureStorage.getBoolean("is_premium", false)
        _subscriptionPlan.value = secureStorage.getString("subscription_plan", "") ?: ""
    }

    fun loginWithEmail(email: String, password: String) {
        _isLoading.value = true
        _error.value = null
        viewModelScope.launch {
            val result = authRepository.performEmailPasswordLogin(email, password)
            _loginResult.value = result
            _isLoading.value = false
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
        }
    }

    private fun registerPushTokenForCurrentUser() {
        viewModelScope.launch {
            try {
                com.google.firebase.messaging.FirebaseMessaging.getInstance().token
                    .addOnCompleteListener { task ->
                        if (task.isSuccessful) {
                            task.result?.let { token ->
                                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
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
            val ok = shopRepository.performGoogleLogin(idToken, email, name, avatarUrl)
            _isLoading.value = false
            if (ok) {
                _loginResult.value = LoginResult.SUCCESS
                com.example.data.calls.CallSignaling.start()
                registerPushTokenForCurrentUser()
            } else {
                _error.value = Localization.getString("error_login", _appLanguage.value)
            }
        }
    }

    fun facebookSignIn(accessToken: String) {
        _isLoading.value = true
        _error.value = null
        viewModelScope.launch {
            val ok = shopRepository.performFacebookLogin(accessToken)
            _isLoading.value = false
            if (ok) {
                _loginResult.value = LoginResult.SUCCESS
                com.example.data.calls.CallSignaling.start()
                registerPushTokenForCurrentUser()
            } else {
                _error.value = Localization.getString("error_login", _appLanguage.value)
            }
        }
    }

    fun signupWithEmail(email: String, name: String, phone: String, password: String) {
        _isLoading.value = true
        _error.value = null
        viewModelScope.launch {
            val result = authRepository.performEmailPasswordSignup(email, name, phone, password)
            _signupResult.value = result
            _isLoading.value = false
            if (result != SignupResult.SUCCESS) {
                val lang = _appLanguage.value
                _error.value = when (result) {
                    SignupResult.INVALID_GMAIL -> Localization.getString("error_invalid_email", lang)
                    SignupResult.ALREADY_EXISTS -> Localization.getString("error_already_exists", lang)
                    else -> Localization.getString("error_network", lang)
                }
            } else {
                com.example.data.calls.CallSignaling.start()
                registerPushTokenForCurrentUser()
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
        val sent = authRepository.requestPasswordReset(email)
        if (sent) {
            _otpSent.value = email
        } else {
            _otpSent.value = null
        }
        _isLoading.value = false
        return sent
    }

    suspend fun verifyPasswordReset(email: String, code: String): Boolean {
        _isLoading.value = true
        val valid = authRepository.verifyPasswordReset(email, code)
        if (valid) {
            _verificationCode = code
        }
        _isLoading.value = false
        return valid
    }

    suspend fun updatePassword(email: String, newPassword: String): Boolean {
        _isLoading.value = true
        val success = authRepository.updatePassword(email, _verificationCode, newPassword)
        _isLoading.value = false
        return success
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
