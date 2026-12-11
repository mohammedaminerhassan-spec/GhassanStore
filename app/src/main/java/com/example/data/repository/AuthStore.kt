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
            // G-37: local fallback must match on the email COLUMN (merchant
            // PKs are server ids), and only for definitive/transport-class
            // failures — a 429 must not be masked as "email is free".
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
        val clearGenAtEntry = session.currentClearGeneration()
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
        val previousId = com.example.core.security.TokenStore.getUserId()
            ?: secureStorage.getString(SecureStorage.KEY_USER_ID, null)
        val crossUser = !previousId.isNullOrBlank() && previousId != canonicalId
        if (crossUser) {
            session.clearSessionLocal()
        }
        session.awaitPendingLocalClear()
        if (session.currentClearGeneration() != clearGenAtEntry) {
            // A clear raced past our await (another logout/login interleaved):
            // re-await the newest chained clear so its key removals cannot
            // land after the writes below (G-01/G-38).
            session.awaitPendingLocalClear()
        }
        // Critical keys throw SecureStorageUnavailableException when the
        // Keystore is flaky. Writing them all inside one try used to skip the
        // user id and every profile key after the first failure. Each write is
        // now independent, so one failed key cannot destroy the whole session.
        if (token.isNotEmpty()) {
            // F-18: single-writer routing — the access/refresh pair is written
            // atomically w.r.t. the refresh authenticator (TokenRefreshLock),
            // so a login can never clobber a half-rotated pair. Memory is
            // updated first inside setTokenPair, so a Keystore failure keeps
            // the live session usable; durability is verified below (G-38).
            val durable = com.example.core.security.TokenStore.setTokenPair(
                token, refreshToken?.takeIf { it.isNotEmpty() }
            )
            com.example.core.security.TokenStore.setUserId(canonicalId)
            if (refreshToken.isNullOrEmpty() && crossUser) {
                // G-38: never inherit the previous account's refresh token.
                // (Removal only — F's TokenStore has no pair-clear API, and
                // removing a stale key cannot create a mixed pair.)
                runCatching { secureStorage.remove(SecureStorage.KEY_REFRESH_TOKEN) }
            }
            // G-38: read-back verify — a swallowed put failure must be visible
            // (the in-memory token keeps this session alive; the next launch
            // will surface it as logged-out, but logs/tests can see it now).
            val storedToken = runCatching { secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN) }.getOrNull()
            if (!durable || storedToken != token) {
                android.util.Log.w("AuthStore", "auth token not durable after persist (keystore flaky); memory-only session")
            }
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
    /**
     * @param failedToken the access token the caller just saw rejected, when
     * known. G-10: with a known failed token this is a no-op success when
     * storage already holds a different (rotated) token — AuthExpired events
     * alone must not force a fresh rotation on every occurrence.
     */
    suspend fun tryRefreshTokenSilently(failedToken: String? = null): Boolean = withContext(Dispatchers.IO) {
        // Shared single-flight with the OkHttp Authenticator (blocking
        // refresh on this IO thread): both paths serialize on the same
        // monitor inside refreshBlocking, so a silent refresh can never
        // race a 401-driven refresh with the same refresh token.
        val current = com.example.core.security.TokenStore.getToken()
            ?: secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
        if (!current.isNullOrBlank() && failedToken != null && current != failedToken) {
            // Another path already rotated past the token that failed.
            return@withContext true
        }
        val refreshed = try {
            com.example.core.di.NetworkModule.refreshBlocking(refreshClient, secureStorage, current)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        refreshed != null && refreshed.isNotBlank()
    }

    suspend fun fetchMe(): UserDto? = withContext(Dispatchers.IO) {
        return@withContext try {
            val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN) ?: return@withContext null
            val response = authApiService.getMe("Bearer $token")
            // M-25 (minimal, signature kept): a 401 here means revocation/
            // expiry (authenticator already tried to refresh), anything else
            // is transient — logged distinctly instead of conflated as null.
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
        // G-02: capture auth + refresh + owner synchronously BEFORE launching
        // (or clearing) — the previous code read them inside the IO job that
        // raced clearSessionLocal's key removals, losing the server logout.
        val capturedToken = com.example.core.security.TokenStore.getToken()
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
        session.clearSessionLocal(capturedOwner)
    }
    private fun persistUserSession(merchant: MerchantEntity) {
        // Per-key isolation (same invariant as applySession): one failed
        // secure write must not skip the remaining keys.
        // F-18: user id goes through the single-writer TokenStore, never a
        // direct SecureStorage put (login/refresh pair safety).
        com.example.core.security.TokenStore.setUserId(merchant.id)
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
            MediaStorage.copyUriToPersistent(context, Uri.parse(avatar), "profile_avatar")
        } else avatar
        val persistentCover = if (cover.startsWith("content://")) {
            MediaStorage.copyUriToPersistent(context, Uri.parse(cover), "profile_cover")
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
                    coverUri = remoteCover,
                    storeResponseTime = responseTime?.trim(),
                    storePaymentInfo = paymentInfo?.trim()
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
        // The endpoint answers for the *current* token's account only.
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
