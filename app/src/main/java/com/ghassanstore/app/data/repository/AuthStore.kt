package com.ghassanstore.app.data.repository
import android.content.Context
import android.net.Uri
import com.ghassanstore.app.core.security.SecureStorage
import com.ghassanstore.app.core.security.StorageKeys
import com.ghassanstore.app.data.ai.remote.AuthApiService
import com.ghassanstore.app.data.ai.remote.GoogleLoginRequestDto
import com.ghassanstore.app.data.ai.remote.LoginRequestDto
import com.ghassanstore.app.data.ai.remote.LoginResponseDto
import com.ghassanstore.app.data.ai.remote.RegisterRequestDto
import com.ghassanstore.app.data.ai.remote.UserDto
import com.ghassanstore.app.data.database.MerchantEntity
import com.ghassanstore.app.data.database.ShopDao
import com.ghassanstore.app.data.media.MediaStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.net.toUri
class AuthStore(
    private val context: Context,
    private val shopDao: ShopDao,
    private val secureStorage: SecureStorage,
    private val appScope: CoroutineScope,
    private val authApiService: AuthApiService,
    private val session: SessionState,
    private val refreshClient: okhttp3.OkHttpClient
) {
    fun isValidEmail(email: String): Boolean {
        val trimmed = email.trim()
        return android.util.Patterns.EMAIL_ADDRESS.matcher(trimmed).matches()
    }
    suspend fun checkEmailExists(email: String): Boolean {
        val clean = email.trim().lowercase()
        return try {
            val resp = authApiService.checkEmailExists(clean)
            if (resp.isSuccessful) resp.body()?.exists == true
            else if (resp.code() == 404 || resp.code() in 500..599) shopDao.getMerchantByEmail(clean) != null
            else false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            shopDao.getMerchantByEmail(clean) != null
        }
    }
    suspend fun performEmailPasswordLogin(login: String, password: String): LoginResult = withContext(Dispatchers.IO) {
        val clean = login.trim().lowercase()
        if (clean.isEmpty() || password.isEmpty()) return@withContext LoginResult.INVALID_GMAIL
        try {
            val response = authApiService.login(
                LoginRequestDto(clean, password)
            )
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && !body.token.isNullOrEmpty()) {
                    applySession(body.token, body.refreshToken, body.user)
                    return@withContext LoginResult.SUCCESS
                }
                return@withContext LoginResult.WRONG_PASSWORD
            } else {
                val code = response.code()
                return@withContext when (code) {
                    401 -> LoginResult.WRONG_PASSWORD
                    403 -> LoginResult.ACCOUNT_SUSPENDED
                    404 -> LoginResult.USER_NOT_FOUND
                    409 -> LoginResult.GOOGLE_ACCOUNT
                    429 -> LoginResult.TOO_MANY_REQUESTS
                    else -> LoginResult.NETWORK_ERROR
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withContext LoginResult.NETWORK_ERROR
        }
    }
    suspend fun performEmailPasswordSignup(email: String, name: String, phone: String, password: String): SignupResult = withContext(Dispatchers.IO) {
        val cleanEmail = email.trim().lowercase()
        if (!isValidEmail(cleanEmail)) {
            return@withContext SignupResult.INVALID_GMAIL
        }
        if (password.length < 8) {
            return@withContext SignupResult.WEAK_PASSWORD
        }
        try {
            val response = authApiService.register(
                RegisterRequestDto(name, cleanEmail, phone.trim(), password)
            )
            if (response.isSuccessful) {
                val body = response.body()
                val token = body?.token
                if (body != null && !token.isNullOrEmpty()) {
                    applySession(token, body.refreshToken, body.user)
                    return@withContext SignupResult.SUCCESS
                }
                return@withContext SignupResult.NETWORK_ERROR
            } else {
                val code = response.code()
                val serverCode = if (code == 400) parseErrorCode(response) else ""
                return@withContext when {
                    code == 409 -> SignupResult.ALREADY_EXISTS
                    code == 400 && (serverCode == "email_already_exists" || serverCode == "account_exists") -> SignupResult.ALREADY_EXISTS
                    code == 400 && serverCode == "password_too_short" -> SignupResult.WEAK_PASSWORD
                    code == 400 && serverCode == "invalid_email" -> SignupResult.INVALID_GMAIL
                    code == 422 -> SignupResult.INVALID_GMAIL
                    else -> SignupResult.NETWORK_ERROR
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withContext SignupResult.NETWORK_ERROR
        }
    }
    suspend fun performGoogleLogin(idToken: String, email: String, name: String, avatarUrl: String): Boolean = withContext(Dispatchers.IO) {
        if (idToken.isBlank()) return@withContext false
        try {
            val response = authApiService.googleLogin(GoogleLoginRequestDto(idToken, email, name, avatarUrl))
            val googleBody = response.body()
            if (response.isSuccessful && googleBody != null && !googleBody.token.isNullOrEmpty()) {
                applyBackendSession(googleBody)
                true
            } else {
                false
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }
    suspend fun performFacebookLogin(firebaseIdToken: String): Boolean = withContext(Dispatchers.IO) {
        if (firebaseIdToken.isBlank()) return@withContext false
        try {
            val firebaseResponse = try {
                authApiService.firebaseLogin(
                    com.ghassanstore.app.data.ai.remote.FirebaseLoginRequestDto(firebaseIdToken)
                )
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
              catch (_: Exception) { null }
            val fbBody = firebaseResponse?.body()
            if (firebaseResponse?.isSuccessful == true && fbBody != null && !fbBody.token.isNullOrEmpty()) {
                applyBackendSession(fbBody)
                return@withContext true
            }
            false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }
    private suspend fun applyBackendSession(response: LoginResponseDto) {
        applySession(response.token, response.refreshToken, response.user)
    }
    private fun idFromToken(token: String): String? {
        return try {
            val parts = token.split('.')
            if (parts.size < 2) {
                null
            } else {
                val payload = String(
                    android.util.Base64.decode(
                        parts[1],
                        android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
                    ),
                    Charsets.UTF_8
                )
                org.json.JSONObject(payload).optString("sub").takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun applySession(token: String, refreshToken: String?, user: UserDto?) {
        val clearGenAtEntry = session.currentClearGeneration()
        val email = user?.email?.trim()?.lowercase().orEmpty()
        val phone = user?.phone.orEmpty()
        val canonicalId = user?.id?.takeIf { it.isNotBlank() }
            ?: idFromToken(token)
            ?: email.takeIf { it.isNotBlank() }
            ?: phone.takeIf { it.isNotBlank() }
        if (canonicalId.isNullOrBlank()) {
            // No usable identity in the response: refuse to invent one from
            // the token hash (collisions would merge different accounts).
            android.util.Log.w("AuthStore", "login response carried no usable identity; session not applied")
            return
        }
        val previousId = com.ghassanstore.app.core.security.TokenStore.getUserId()
            ?: secureStorage.getString(SecureStorage.KEY_USER_ID, null)
        val crossUser = !previousId.isNullOrBlank() && previousId != canonicalId
        if (crossUser) {
            session.clearSessionLocal()
        }
        session.awaitPendingLocalClear()
        if (session.currentClearGeneration() != clearGenAtEntry) {
            session.awaitPendingLocalClear()
        }
        if (token.isNotEmpty()) {
            val durable = com.ghassanstore.app.core.security.TokenStore.setTokenPair(
                token, refreshToken?.takeIf { it.isNotEmpty() }
            )
            com.ghassanstore.app.core.security.TokenStore.setUserId(canonicalId)
            if (refreshToken.isNullOrEmpty() && crossUser) {
                runCatching { secureStorage.remove(SecureStorage.KEY_REFRESH_TOKEN) }
            }
            val storedToken = runCatching { secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN) }.getOrNull()
            if (!durable || storedToken != token) {
                android.util.Log.w("AuthStore", "auth token not durable after persist (keystore flaky); memory-only session")
            }
        }
        email.takeIf { it.isNotBlank() }?.let { runCatching { secureStorage.putString(StorageKeys.LOGGED_IN_EMAIL, it) } }
        user?.name?.takeIf { it.isNotBlank() }?.let { runCatching { secureStorage.putString(StorageKeys.LOGGED_IN_NAME, it) } }
        phone.takeIf { it.isNotBlank() }?.let { runCatching { secureStorage.putString(StorageKeys.LOGGED_IN_PHONE, it) } }
        user?.resolvedAvatar?.takeIf { it.isNotBlank() }?.let { runCatching { secureStorage.putString(StorageKeys.LOGGED_IN_AVATAR, it) } }
        val isGoogle = user?.authProvider == "google" || user?.isGoogleAccount == true
        val acctType = user?.accountType?.takeIf { it.isNotBlank() } ?: "personal"
        val existing = shopDao.getMerchantById(canonicalId)
        val merchant = if (existing != null) {
            existing.copy(
                name = user?.name?.takeIf { it.isNotBlank() } ?: existing.name,
                phone = phone.ifEmpty { existing.phone },
                avatarUri = user?.resolvedAvatar?.takeIf { it.isNotBlank() } ?: existing.avatarUri,
                coverUri = user?.coverUri?.takeIf { it.isNotBlank() } ?: existing.coverUri,
                isGoogleAccount = isGoogle,
                accountType = acctType,
                storeDescription = user?.storeDescription?.takeIf { it.isNotBlank() } ?: existing.storeDescription,
                storeAddress = user?.storeAddress?.takeIf { it.isNotBlank() } ?: existing.storeAddress,
                storeResponseTime = user?.storeResponseTime?.takeIf { it.isNotBlank() } ?: existing.storeResponseTime,
                storePaymentInfo = user?.storePaymentInfo?.takeIf { it.isNotBlank() } ?: existing.storePaymentInfo
            )
        } else {
            MerchantEntity(
                id = canonicalId,
                name = user?.name ?: "",
                phone = phone,
                email = email,
                avatarUri = user?.resolvedAvatar ?: "",
                coverUri = user?.coverUri ?: "",
                followersCount = 0,
                productsCount = 0,
                reelsCount = 0,
                isGoogleAccount = isGoogle,
                accountType = acctType,
                storeDescription = user?.storeDescription ?: "",
                storeAddress = user?.storeAddress ?: "",
                storeResponseTime = user?.storeResponseTime ?: "",
                storePaymentInfo = user?.storePaymentInfo ?: ""
            )
        }
        shopDao.insertMerchant(merchant)
        persistUserSession(merchant)
        session.setCurrentUser(merchant)
    }
    suspend fun tryRefreshTokenSilently(failedToken: String? = null): Boolean = withContext(Dispatchers.IO) {
        val current = com.ghassanstore.app.core.security.TokenStore.getToken()
            ?: secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
        if (!current.isNullOrBlank() && failedToken != null && current != failedToken) {
            return@withContext true
        }
        val refreshed = try {
            com.ghassanstore.app.core.di.NetworkModule.refreshBlocking(refreshClient, secureStorage, current)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        refreshed != null && refreshed.isNotBlank()
    }

    suspend fun fetchMe(): UserDto? = withContext(Dispatchers.IO) {
        return@withContext try {
            val token = com.ghassanstore.app.core.security.TokenStore.getToken()
                ?: secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
                ?: return@withContext null
            val response = authApiService.getMe("Bearer $token")
            if (response.isSuccessful) response.body()?.user else {
                android.util.Log.w("AuthStore", "fetchMe HTTP ${response.code()}")
                null
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
    suspend fun deleteAccount(password: String? = null): Boolean = withContext(Dispatchers.IO) {
        return@withContext try {
            val cleanPassword = password?.takeIf { it.isNotBlank() }
            val refreshFallback = if (cleanPassword == null) {
                secureStorage.getString(SecureStorage.KEY_REFRESH_TOKEN)
            } else null
            val response = authApiService.deleteAccount(
                com.ghassanstore.app.data.ai.remote.DeleteAccountRequestDto(cleanPassword, refreshFallback)
            )
            if (response.isSuccessful) {
                session.wipeLocalData()
                true
            } else false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
    fun logout() {
        val capturedFcmToken = runCatching {
            secureStorage.getString(com.ghassanstore.app.core.security.StorageKeys.ACTIVE_FCM_TOKEN, null)
        }.getOrNull()
        val capturedToken = com.ghassanstore.app.core.security.TokenStore.getToken()
            ?: runCatching { secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN) }.getOrNull()
        val capturedRefresh = runCatching { secureStorage.getString(SecureStorage.KEY_REFRESH_TOKEN) }.getOrNull()
        val capturedOwner = session.currentUserValue()?.id
            ?: runCatching { secureStorage.getString(SecureStorage.KEY_USER_ID, null) }.getOrNull()
        appScope.launch(Dispatchers.IO) {
            val token = capturedToken
            val refresh = capturedRefresh
            val fcmToken = capturedFcmToken
            if (!token.isNullOrBlank()) {
                try {
                    authApiService.logout(
                        "Bearer $token",
                        com.ghassanstore.app.data.ai.remote.LogoutRequestDto(
                            refresh_token = refresh ?: "",
                            push_token = fcmToken ?: ""
                        )
                    )
                } catch (_: Exception) {}
            }
            if (capturedOwner.isNullOrBlank() || session.currentUserValue()?.id == null) {
                try { secureStorage.remove(com.ghassanstore.app.core.security.StorageKeys.ACTIVE_FCM_TOKEN) } catch (_: Exception) {}
            }
        }
        session.clearSessionLocal(capturedOwner)
    }
    private fun persistUserSession(merchant: MerchantEntity) {
        com.ghassanstore.app.core.security.TokenStore.setUserId(merchant.id)
        val writes: List<Pair<String, String>> = listOf(
            StorageKeys.LOGGED_IN_EMAIL to merchant.email.ifBlank { merchant.id },
            StorageKeys.LOGGED_IN_NAME to merchant.name,
            StorageKeys.LOGGED_IN_PHONE to merchant.phone,
            StorageKeys.LOGGED_IN_AVATAR to merchant.avatarUri,
            StorageKeys.LOGGED_IN_COVER to merchant.coverUri,
            StorageKeys.LOGGED_IN_RESPONSE_TIME to merchant.storeResponseTime,
            StorageKeys.LOGGED_IN_PAYMENT_INFO to merchant.storePaymentInfo
        )
        for ((key, value) in writes) {
            runCatching { secureStorage.putString(key, value) }
                .onFailure { android.util.Log.w("AuthStore", "session persist failed key=$key user=${merchant.id}", it) }
        }
    }
    suspend fun updateProfile(name: String, phone: String, avatar: String, cover: String, responseTime: String? = null, paymentInfo: String? = null) = withContext(Dispatchers.IO) {
        val current = session.currentUserValue() ?: return@withContext
        val persistentAvatar = if (avatar.startsWith("content://")) {
            MediaStorage.copyUriToPersistent(context, (avatar).toUri(), "profile_avatar")
        } else avatar
        val persistentCover = if (cover.startsWith("content://")) {
            MediaStorage.copyUriToPersistent(context, (cover).toUri(), "profile_cover")
        } else cover
        val updated = current.copy(
            name = name,
            phone = phone,
            avatarUri = persistentAvatar,
            coverUri = persistentCover,
            storeResponseTime = responseTime?.trim() ?: current.storeResponseTime,
            storePaymentInfo = paymentInfo?.trim() ?: current.storePaymentInfo
        )
        shopDao.insertMerchant(updated)
        persistUserSession(updated)
        session.setCurrentUser(updated)
        val remoteAvatar = persistentAvatar.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: ""
        val remoteCover = persistentCover.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: ""
        try {
            val resp = authApiService.updateProfile(
                com.ghassanstore.app.data.ai.remote.UpdateProfileRequestDto(
                    name = name.trim(),
                    phone = phone.trim(),
                    avatarUri = remoteAvatar,
                    coverUri = remoteCover,
                    storeResponseTime = responseTime?.trim(),
                    storePaymentInfo = paymentInfo?.trim()
                )
            )
            if (!resp.isSuccessful) throw IllegalStateException("profile sync failed: HTTP ${resp.code()}")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (session.currentUserValue()?.id == current.id) {
                shopDao.insertMerchant(current)
                persistUserSession(current)
                session.setCurrentUser(current)
            }
            throw e
        }
        Unit
    }
    suspend fun updatePremiumStatus(planId: String, active: Boolean) {
        val user = session.currentUserValue() ?: return
        val updated = user.copy(hasSubscription = active)
        session.setCurrentUser(updated)
        shopDao.updateMerchant(updated)
    }
    suspend fun checkPremiumStatus(userId: String): Boolean {
        if (userId.isBlank()) return false
        val currentId = session.currentUserValue()?.id
        if (currentId != null && currentId != userId) return false
        return try {
            val response = authApiService.getSubscriptionStatus()
            response.isSuccessful && response.body()?.active == true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
    suspend fun requestPasswordResetByEmail(email: String): Boolean {
        return try {
            authApiService
                .requestPasswordReset(com.ghassanstore.app.data.ai.remote.PasswordResetRequestDto(email))
                .isSuccessful
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
    suspend fun verifyPasswordResetCode(email: String, code: String): Boolean {
        return try {
            val resp = authApiService
                .verifyResetCode(com.ghassanstore.app.data.ai.remote.VerifyResetCodeRequestDto(email, code))
            resp.isSuccessful && resp.body()?.valid == true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
    suspend fun deactivateProfessionalMode(): Result<MerchantEntity> = withContext(Dispatchers.IO) {
        return@withContext try {
            val response = authApiService.deactivateProfessionalMode()
            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception("HTTP ${response.code()}"))
            }
            val dto = response.body()?.user
            val current = session.currentUserValue()
                ?: return@withContext Result.failure(Exception("No active session"))
            val updated = current.copy(
                name = dto?.name?.takeIf { it.isNotBlank() } ?: current.name,
                avatarUri = dto?.resolvedAvatar?.takeIf { it.isNotBlank() } ?: current.avatarUri,
                coverUri = dto?.coverUri?.takeIf { it.isNotBlank() } ?: current.coverUri,
                accountType = dto?.accountType?.takeIf { it.isNotBlank() } ?: "personal"
            ).resolved()
            shopDao.insertMerchant(updated)
            persistUserSession(updated)
            session.setCurrentUser(updated)
            Result.success(updated)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    suspend fun activateProfessionalMode(
        storeName: String,
        storeDescription: String,
        storeAddress: String,
        avatarUri: String,
        coverUri: String
    ): Result<MerchantEntity> = withContext(Dispatchers.IO) {
        return@withContext try {
            val response = authApiService.activateProfessionalMode(
                com.ghassanstore.app.data.ai.remote.ActivateProfessionalModeRequestDto(
                    storeName = storeName.trim(),
                    storeDescription = storeDescription.trim(),
                    storeAddress = storeAddress.trim(),
                    avatarUri = avatarUri.trim(),
                    coverUri = coverUri.trim()
                )
            )
            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception("HTTP ${response.code()}"))
            }
            val dto = response.body()?.user
            val current = session.currentUserValue()
                ?: return@withContext Result.failure(Exception("No active session"))
            val updated = current.copy(
                name = dto?.name?.takeIf { it.isNotBlank() } ?: storeName.trim(),
                avatarUri = dto?.resolvedAvatar?.takeIf { it.isNotBlank() } ?: avatarUri.ifBlank { current.avatarUri },
                coverUri = dto?.coverUri?.takeIf { it.isNotBlank() } ?: coverUri.ifBlank { current.coverUri },
                accountType = dto?.accountType?.takeIf { it.isNotBlank() } ?: "professional",
                storeDescription = dto?.storeDescription?.ifBlank { storeDescription.trim() } ?: storeDescription.trim(),
                storeAddress = dto?.storeAddress?.ifBlank { storeAddress.trim() } ?: storeAddress.trim()
            ).resolved()
            shopDao.insertMerchant(updated)
            persistUserSession(updated)
            session.setCurrentUser(updated)
            Result.success(updated)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
