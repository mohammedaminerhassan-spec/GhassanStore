package com.example.data.repository
import android.content.Context
import android.net.Uri
import com.example.core.security.SecureStorage
import com.example.core.security.StorageKeys
import com.example.data.ai.remote.AuthApiService
import com.example.data.ai.remote.GoogleLoginRequestDto
import com.example.data.ai.remote.LoginRequestDto
import com.example.data.ai.remote.LoginResponseDto
import com.example.data.ai.remote.RegisterRequestDto
import com.example.data.ai.remote.UserDto
import com.example.data.database.MerchantEntity
import com.example.data.database.ShopDao
import com.example.data.media.MediaStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
class AuthStore(
    private val context: Context,
    private val shopDao: ShopDao,
    private val secureStorage: SecureStorage,
    private val appScope: CoroutineScope,
    private val authApiService: AuthApiService,
    private val session: SessionState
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
            else shopDao.getMerchantById(clean) != null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            shopDao.getMerchantById(clean) != null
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
                    code == 400 && serverCode == "email_already_exists" -> SignupResult.ALREADY_EXISTS
                    code == 400 && serverCode == "Password too short" -> SignupResult.WEAK_PASSWORD
                    code == 400 && serverCode == "Invalid email" -> SignupResult.INVALID_GMAIL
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
                    com.example.data.ai.remote.FirebaseLoginRequestDto(firebaseIdToken)
                )
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
              catch (_: Exception) { null }
            val fbBody = firebaseResponse?.body()
            if (firebaseResponse?.isSuccessful == true && fbBody != null && !fbBody.token.isNullOrEmpty()) {
                applyBackendSession(fbBody)
                return@withContext true
            }
            // No legacy fallback: the old code sent this Firebase ID token
            // as a Facebook access_token, which the legacy endpoint can
            // never validate (wrong token type) — a dead path pretending
            // to be a fallback. A real FB-token login needs the FB SDK
            // access token plumbed in separately.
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
    /**
     * Reads the `sub` claim of a backend access token. The backend signs
     * `sub = merchant id`, so this is a reliable identity even when the
     * `user` object of a successful login response is missing or partial
     * (an older proxy or a truncated body used to strip it).
     */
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
        val email = user?.email?.trim()?.lowercase().orEmpty()
        val phone = user?.phone.orEmpty()
        // The token is the authoritative credential. A missing/partial user
        // object must never turn a successful server response into a silent
        // logout: derive the identity from the token (JWT `sub`, then a stable
        // token id) and persist the session anyway. Previously this returned
        // early, so callers saw SUCCESS and navigated while nothing was stored.
        // JWT `sub` (server merchant id) outranks email/phone: it is the
        // authoritative identity (see idFromToken above), unlike an email
        // which can change when the user edits their profile.
        val canonicalId = user?.id?.takeIf { it.isNotBlank() }
            ?: idFromToken(token)
            ?: email.takeIf { it.isNotBlank() }
            ?: phone.takeIf { it.isNotBlank() }
            ?: "token_" + token.hashCode().toUInt().toString(16)
        val previousId = secureStorage.getString(SecureStorage.KEY_USER_ID, null)
        if (!previousId.isNullOrBlank() && previousId != canonicalId) {
            session.clearSessionLocal()
        }
        session.awaitPendingLocalClear()
        // Critical keys throw SecureStorageUnavailableException when the
        // Keystore is flaky. Writing them all inside one try used to skip the
        // user id and every profile key after the first failure. Each write is
        // now independent, so one failed key cannot destroy the whole session.
        if (token.isNotEmpty()) {
            runCatching { secureStorage.putString(SecureStorage.KEY_AUTH_TOKEN, token) }
                .onFailure { android.util.Log.w("AuthStore", "could not persist auth token", it) }
            com.example.data.ai.remote.TokenStore.setToken(token)
            if (!refreshToken.isNullOrEmpty()) {
                runCatching { secureStorage.putString(SecureStorage.KEY_REFRESH_TOKEN, refreshToken) }
            }
            runCatching { secureStorage.putString(SecureStorage.KEY_USER_ID, canonicalId) }
        }
        // Only non-blank values overwrite: a partial user object (the case
        // this function exists to survive) must not blank a stored profile.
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
                storeAddress = user?.storeAddress?.takeIf { it.isNotBlank() } ?: existing.storeAddress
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
                storeAddress = user?.storeAddress ?: ""
            )
        }
        shopDao.insertMerchant(merchant)
        persistUserSession(merchant)
        session.setCurrentUser(merchant)
    }
    suspend fun tryRefreshTokenSilently(): Boolean = withContext(Dispatchers.IO) {
        return@withContext com.example.core.di.TokenRefreshLock.lock.withLock {
            val refreshToken = secureStorage.getString(SecureStorage.KEY_REFRESH_TOKEN)
            if (refreshToken.isNullOrBlank()) return@withLock false
            try {
                val resp = authApiService.refreshToken(
                    com.example.data.ai.remote.RefreshTokenRequestDto(refresh_token = refreshToken)
                )
                val body = resp.body()
                if (resp.isSuccessful && body != null && body.token.isNotBlank()) {
                    // In-memory token FIRST: if the secure put then fails
                    // (flaky Keystore), the live session still uses the new
                    // token instead of the stale expired one.
                    com.example.data.ai.remote.TokenStore.setToken(body.token)
                    runCatching { secureStorage.putString(SecureStorage.KEY_AUTH_TOKEN, body.token) }
                    if (body.refresh_token.isNotBlank()) {
                        // A failed refresh-token put used to throw into the
                        // outer catch and report refresh FAILURE even though
                        // the in-memory session above already holds the new
                        // access token — callers then wiped a live session.
                        runCatching { secureStorage.putString(SecureStorage.KEY_REFRESH_TOKEN, body.refresh_token) }
                            .onFailure { android.util.Log.w("AuthStore", "could not persist rotated refresh token", it) }
                    }
                    com.example.core.di.RefreshFailFast.reset()
                    true
                } else {
                    false
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
    }

    suspend fun fetchMe(): UserDto? = withContext(Dispatchers.IO) {
        return@withContext try {
            val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN) ?: return@withContext null
            val response = authApiService.getMe("Bearer $token")
            if (response.isSuccessful) response.body()?.user else null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
    suspend fun deleteAccount(password: String? = null): Boolean = withContext(Dispatchers.IO) {
        return@withContext try {
            val response = authApiService.deleteAccount(
                com.example.data.ai.remote.DeleteAccountRequestDto(password?.takeIf { it.isNotBlank() })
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
        // Secure-storage reads are Keystore IPC; logout is typically invoked
        // from the main thread. Read + remote-logout on IO, but clear the
        // local session synchronously so the UI/token stop immediately.
        // M9: capture the FCM token synchronously BEFORE launching — the
        // clearSessionLocal IO job removes it, and the previous code raced
        // its own read against that removal (push_token="" leaked the
        // device registration to the next account).
        val capturedFcmToken = runCatching {
            secureStorage.getString(com.example.core.security.StorageKeys.ACTIVE_FCM_TOKEN, null)
        }.getOrNull()
        appScope.launch(Dispatchers.IO) {
            val token = runCatching { secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN) }.getOrNull()
            val refresh = runCatching { secureStorage.getString(SecureStorage.KEY_REFRESH_TOKEN) }.getOrNull()
            val fcmToken = capturedFcmToken
            if (!token.isNullOrBlank()) {
                try {
                    authApiService.logout(
                        "Bearer $token",
                        com.example.data.ai.remote.LogoutRequestDto(
                            refresh_token = refresh ?: "",
                            push_token = fcmToken ?: ""
                        )
                    )
                } catch (_: Exception) {}
            }
            // The device is no longer registered for this account.
            try { secureStorage.remove(com.example.core.security.StorageKeys.ACTIVE_FCM_TOKEN) } catch (_: Exception) {}
        }
        session.clearSessionLocal()
    }
    private fun persistUserSession(merchant: MerchantEntity) {
        // Per-key isolation (same invariant as applySession): one failed
        // secure write must not skip the remaining keys.
        val writes: List<Pair<String, String>> = listOf(
            SecureStorage.KEY_USER_ID to merchant.id,
            StorageKeys.LOGGED_IN_EMAIL to merchant.email.ifBlank { merchant.id },
            StorageKeys.LOGGED_IN_NAME to merchant.name,
            StorageKeys.LOGGED_IN_PHONE to merchant.phone,
            StorageKeys.LOGGED_IN_AVATAR to merchant.avatarUri,
            StorageKeys.LOGGED_IN_COVER to merchant.coverUri
        )
        for ((key, value) in writes) {
            runCatching { secureStorage.putString(key, value) }
                .onFailure { android.util.Log.w("AuthStore", "session persist failed key=$key user=${merchant.id}", it) }
        }
    }
    suspend fun updateProfile(name: String, phone: String, avatar: String, cover: String) = withContext(Dispatchers.IO) {
        val current = session.currentUserValue() ?: return@withContext
        val persistentAvatar = if (avatar.startsWith("content://")) {
            MediaStorage.copyUriToPersistent(context, Uri.parse(avatar), "profile_avatar")
        } else avatar
        val persistentCover = if (cover.startsWith("content://")) {
            MediaStorage.copyUriToPersistent(context, Uri.parse(cover), "profile_cover")
        } else cover
        val updated = current.copy(
            name = name,
            phone = phone,
            avatarUri = persistentAvatar,
            coverUri = persistentCover
        )
        shopDao.insertMerchant(updated)
        persistUserSession(updated)
        session.setCurrentUser(updated)
        // Server sync (P1-23): profile edits used to live only on this
        // device. Name/phone always sync; avatar/cover sync when remote
        // (ShopRepository uploads picked images before delegating here —
        // anything still device-local is sent as "" and the server keeps
        // its current value). On failure the optimistic local copy is
        // rolled back and the error propagates to the ViewModel.
        val remoteAvatar = persistentAvatar.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: ""
        val remoteCover = persistentCover.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: ""
        try {
            val resp = authApiService.updateProfile(
                com.example.data.ai.remote.UpdateProfileRequestDto(
                    name = name.trim(),
                    phone = phone.trim(),
                    avatarUri = remoteAvatar,
                    coverUri = remoteCover
                )
            )
            if (!resp.isSuccessful) throw IllegalStateException("profile sync failed: HTTP ${resp.code()}")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            shopDao.insertMerchant(current)
            persistUserSession(current)
            session.setCurrentUser(current)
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
                .requestPasswordReset(com.example.data.ai.remote.PasswordResetRequestDto(email))
                .isSuccessful
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
    suspend fun verifyPasswordResetCode(email: String, code: String): Boolean {
        return try {
            authApiService
                .verifyResetCode(com.example.data.ai.remote.VerifyResetCodeRequestDto(email, code))
                .isSuccessful
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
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
                com.example.data.ai.remote.ActivateProfessionalModeRequestDto(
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
