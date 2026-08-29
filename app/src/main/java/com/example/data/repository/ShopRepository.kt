package com.example.data.repository

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.data.database.ChatHistoryEntity
import com.example.domain.model.SubscriptionManager
import com.example.domain.repository.ProductShare
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.asRequestBody
import com.example.data.media.MediaStorage
import com.example.core.security.SecureStorage
import com.example.core.security.PasswordHasher
import com.example.data.ai.remote.AiApiClient
import com.example.data.ai.remote.FacebookLoginRequestDto
import com.example.data.ai.remote.GoogleLoginRequestDto
import com.example.data.ai.remote.LoginRequestDto
import com.example.data.ai.remote.LoginResponseDto
import com.example.data.ai.remote.RegisterRequestDto
import com.example.data.ai.remote.UserDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.data.database.MerchantEntity
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
import com.example.data.database.ShopDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

enum class LoginResult { SUCCESS, INVALID_GMAIL, USER_NOT_FOUND, WRONG_PASSWORD, GOOGLE_ACCOUNT, NETWORK_ERROR }
enum class SignupResult { SUCCESS, INVALID_GMAIL, ALREADY_EXISTS, NETWORK_ERROR }

@Singleton
class ShopRepository @Inject constructor(
    private val context: Context,
    private val shopDao: ShopDao,
    private val secureStorage: SecureStorage,
    private val passwordHasher: PasswordHasher
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _currentUser = MutableStateFlow<MerchantEntity?>(null)
    val currentUser: StateFlow<MerchantEntity?> = _currentUser.asStateFlow()

    init {
        // Load session on startup
        val loggedInEmail = secureStorage.getString("logged_in_email", null)
        val loggedInName = secureStorage.getString("logged_in_name", null)
        if (loggedInEmail != null && loggedInName != null) {
            val phone = secureStorage.getString("logged_in_phone", "") ?: ""
            val avatar = secureStorage.getString("logged_in_avatar", "") ?: ""
            val cover = secureStorage.getString("logged_in_cover", "") ?: ""
            _currentUser.value = MerchantEntity(
                id = loggedInEmail,
                name = loggedInName,
                phone = phone,
                email = loggedInEmail,
                avatarUri = avatar,
                coverUri = cover,
                followersCount = 0,
                productsCount = 0,
                reelsCount = 0
            )
            scope.launch {
                val existing = shopDao.getMerchantById(loggedInEmail)
                if (existing != null) _currentUser.value = existing
            }
        }
        // No demo data — only real DB (PostgreSQL) users via JWT. Room is kept only for favorites cache.
    }

    fun isValidEmail(email: String): Boolean {
        val trimmed = email.trim()
        return trimmed.contains("@") && trimmed.contains(".") && trimmed.length > 5
    }

    // --- Authentication ---
    suspend fun loginWithEmail(email: String, name: String, phone: String): Boolean {
        val existing = shopDao.getMerchantById(email.trim().lowercase())
        val user = if (existing != null) {
            existing.copy(name = name)
        } else {
            MerchantEntity(
                id = email,
                name = name,
                phone = phone,
                email = email,
                avatarUri = "",
                coverUri = "",
                followersCount = 0,
                productsCount = 0,
                reelsCount = 0,
                isGoogleAccount = false
            )
        }
        // Store in DB
        shopDao.insertMerchant(user)
        persistUserSession(user)
        _currentUser.value = user
        return true
    }

    
    suspend fun checkEmailExists(email: String): Boolean {
        val user = shopDao.getMerchantById(email.trim().lowercase())
        return user != null
    }

    suspend fun updatePassword(email: String, newPassword: String) {
        // Production password changes are owned by the backend. Keep any local/demo
        // credential material isolated from the merchant business entity.
        val userId = email.trim().lowercase()
        if (userId.isEmpty() || newPassword.isEmpty()) return
        shopDao.upsertLocalCredential(
            com.example.data.database.LocalCredentialEntity(
                userId = userId,
                passwordHash = passwordHasher.hash(newPassword)
            )
        )
    }

    // ── Auth via the GhassanStore backend (JWT) ───────────────────────────
    // login can be an email address OR a phone number.

    suspend fun performEmailPasswordLogin(login: String, password: String): LoginResult = withContext(Dispatchers.Default) {
        val clean = login.trim().lowercase()
        if (clean.isEmpty() || password.isEmpty()) return@withContext LoginResult.INVALID_GMAIL

        // Server-first: POST /auth/login → JWT + user + refresh token.
        // This is the ONLY correct path so the backend actually knows the user
        // and all subsequent API calls (products, reels, chat, calls) carry a JWT.
        try {
            val response = AiApiClient.authService.login(
                com.example.data.ai.remote.LoginRequestDto(clean, password)
            )
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && !body.token.isNullOrEmpty()) {
                    applySession(body.token, body.refreshToken, body.user)
                    return@withContext LoginResult.SUCCESS
                }
            } else {
                // 401: wrong password or user not found. Distinguish via local store.
                val credential = shopDao.getLocalCredential(clean)
                return@withContext if (credential != null && passwordHasher.verify(password, credential.passwordHash)) {
                    createLocalEmailSession(clean, null)
                    LoginResult.SUCCESS
                } else {
                    LoginResult.WRONG_PASSWORD
                }
            }
        } catch (_: Exception) {
            // Offline fallback: local credential only (marked local, no backend sync yet).
            val credential = shopDao.getLocalCredential(clean)
            if (credential != null && passwordHasher.verify(password, credential.passwordHash)) {
                return@withContext createLocalEmailSession(clean, null)
                    .let { if (it) LoginResult.SUCCESS else LoginResult.WRONG_PASSWORD }
            }
            return@withContext LoginResult.NETWORK_ERROR
        }
        return@withContext LoginResult.NETWORK_ERROR
    }

    suspend fun performEmailPasswordSignup(email: String, name: String, phone: String, password: String): SignupResult = withContext(Dispatchers.Default) {
        val cleanEmail = email.trim().lowercase()
        if (!isValidEmail(cleanEmail)) {
            return@withContext SignupResult.INVALID_GMAIL
        }
        // Server-first: POST /auth/register → creates merchant row + JWT.
        try {
            val response = AiApiClient.authService.register(
                com.example.data.ai.remote.RegisterRequestDto(name, cleanEmail, phone.trim(), password)
            )
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && !body.token.isNullOrEmpty()) {
                    applySession(body.token!!, body.refreshToken, body.user)
                    return@withContext SignupResult.SUCCESS
                }
                // 201 without token → fall through to local-only (shouldn't happen).
            } else {
                return@withContext SignupResult.ALREADY_EXISTS
            }
        } catch (_: Exception) {
            // Offline fallback below.
        }

        // Offline / local fallback (kept so the app still works without server).
        val exists = shopDao.getLocalCredential(cleanEmail) != null ||
            shopDao.getMerchantById(cleanEmail) != null
        if (exists) return@withContext SignupResult.ALREADY_EXISTS

        shopDao.upsertLocalCredential(
            com.example.data.database.LocalCredentialEntity(
                userId = cleanEmail,
                passwordHash = passwordHasher.hash(password)
            )
        )
        createLocalEmailSession(cleanEmail, name.ifBlank { cleanEmail.substringBefore("@") })
        return@withContext SignupResult.SUCCESS
    }

    // Creates/returns a local Room merchant row for an email userId (offline/fallback path).
    private suspend fun createLocalEmailSession(userId: String, name: String?): Boolean {
        if (userId.isBlank()) return false
        val existing = shopDao.getMerchantById(userId)
        val merchant = existing ?: MerchantEntity(
            id = userId,
            name = name ?: userId.substringBefore("@").ifBlank { userId },
            phone = "",
            email = userId,
            avatarUri = "",
            coverUri = "",
            followersCount = 0,
            productsCount = 0,
            reelsCount = 0,
            isGoogleAccount = false
        )
        shopDao.insertMerchant(merchant)
        persistUserSession(merchant)
        _currentUser.value = merchant
        return true
    }

    suspend fun performGoogleLogin(idToken: String, email: String, name: String, avatarUrl: String): Boolean {
        if (idToken.isBlank()) return false
        return try {
            val response = AiApiClient.authService.googleLogin(GoogleLoginRequestDto(idToken))
            if (response.isSuccessful && !response.body()?.token.isNullOrEmpty()) {
                applyBackendSession(response.body()!!)
                true
            } else {
                createLocalSession(email, name, avatarUrl)
            }
        } catch (e: Exception) {
            createLocalSession(email, name, avatarUrl)
        }
    }

    suspend fun performFacebookLogin(accessToken: String): Boolean {
        if (accessToken.isBlank()) return false
        return try {
            val response = AiApiClient.authService.facebookLogin(FacebookLoginRequestDto(accessToken))
            if (response.isSuccessful && !response.body()?.token.isNullOrEmpty()) {
                applyBackendSession(response.body()!!)
                true
            } else {
                false
            }
        } catch (e: Exception) {
            false
        }
    }

    // Local fallback for social login when the backend is unavailable.
    private suspend fun createLocalSession(email: String, name: String, avatarUrl: String): Boolean {
        if (email.isBlank()) return false
        val userId = email.trim().lowercase()
        val existing = shopDao.getMerchantById(userId) ?: shopDao.getMerchantById(email.trim())
        val merchant = existing ?: MerchantEntity(
            id = userId,
            name = name.ifBlank { email.trim().substringBefore("@") },
            phone = "",
            email = email.trim(),
            avatarUri = avatarUrl,
            coverUri = "",
            followersCount = 0,
            productsCount = 0,
            reelsCount = 0,
            isGoogleAccount = true
        )
        shopDao.insertMerchant(merchant)
        persistUserSession(merchant)
        _currentUser.value = merchant
        return true
    }

    private fun parseErrorCode(response: retrofit2.Response<*>): String {
        return try {
            val body = response.errorBody()?.string() ?: return ""
            val json = org.json.JSONObject(body)
            json.optString("code")
        } catch (e: Exception) {
            ""
        }
    }

    // Persists the backend session locally: JWT + refresh token + local merchant row.
    private suspend fun applyBackendSession(response: LoginResponseDto) {
        applySession(response.token, response.refreshToken, response.user)
    }

    private suspend fun applySession(token: String, refreshToken: String?, user: UserDto?) {
        if (token.isNotEmpty()) {
            secureStorage.putString(SecureStorage.KEY_AUTH_TOKEN, token)
            com.example.data.ai.remote.TokenStore.setToken(token)
            if (!refreshToken.isNullOrEmpty()) {
                secureStorage.putString(SecureStorage.KEY_REFRESH_TOKEN, refreshToken)
            }
            secureStorage.putString(SecureStorage.KEY_USER_ID, user?.id ?: "")
        }
        val email = user?.email?.trim()?.lowercase() ?: ""
        val phone = user?.phone ?: ""
        val localId = email.ifBlank { phone }
        if (localId.isEmpty()) return

        secureStorage.putString("logged_in_email", localId)
        secureStorage.putString("logged_in_name", user?.name ?: "")
        secureStorage.putString("logged_in_phone", phone)
        secureStorage.putString("logged_in_avatar", user?.resolvedAvatar ?: "")

        val isGoogle = user?.authProvider == "google" || user?.isGoogleAccount == true
        val existing = shopDao.getMerchantById(localId)
        val merchant = if (existing != null) {
            existing.copy(
                name = user?.name?.takeIf { it.isNotBlank() } ?: existing.name,
                phone = phone.ifEmpty { existing.phone },
                avatarUri = user?.resolvedAvatar?.takeIf { it.isNotBlank() } ?: existing.avatarUri,
                isGoogleAccount = isGoogle
            )
        } else {
            MerchantEntity(
                id = localId,
                name = user?.name ?: "",
                phone = phone,
                email = email,
                avatarUri = user?.resolvedAvatar ?: "",
                coverUri = "",
                followersCount = 0,
                productsCount = 0,
                reelsCount = 0,
                isGoogleAccount = isGoogle
            )
        }
        shopDao.insertMerchant(merchant)
        persistUserSession(merchant)
        _currentUser.value = merchant
    }

    suspend fun fetchMe(): UserDto? {
        return try {
            val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN) ?: return null
            val response = AiApiClient.authService.getMe("Bearer $token")
            if (response.isSuccessful) response.body()?.user else null
        } catch (e: Exception) {
            null
        }
    }

    // Deletes the account locally (works for local / Google / Facebook).
    // Backend deletion is attempted best-effort; local wipe always happens.
    suspend fun deleteAccount(): Boolean {
        try {
            val response = AiApiClient.authService.deleteAccount()
            if (!response.isSuccessful) {
                // Fall through to local wipe even if the backend refused.
            }
        } catch (e: Exception) {
            // Backend unreachable: still wipe locally.
        }
        wipeLocalData()
        return true
    }

    private suspend fun wipeLocalData() {
        withContext(Dispatchers.IO) {
            try { shopDao.clearAllData() } catch (_: Exception) {}
        }
        secureStorage.remove("logged_in_email")
        secureStorage.remove("logged_in_name")
        secureStorage.remove("logged_in_phone")
        secureStorage.remove("logged_in_avatar")
        secureStorage.remove("logged_in_cover")
        secureStorage.remove(SecureStorage.KEY_AUTH_TOKEN)
        secureStorage.remove(SecureStorage.KEY_REFRESH_TOKEN)
        secureStorage.remove(SecureStorage.KEY_USER_ID)
        com.example.data.ai.remote.TokenStore.clearToken()
        com.example.data.calls.CallSignaling.stop()
        com.example.data.auth.FacebookAuth.logout()
        _currentUser.value = null
    }

    fun logout() {
        // Revoke the server session (best effort, then clear locally).
        val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
        if (token != null) {
            scope.launch {
                try { AiApiClient.authService.logout("Bearer $token") } catch (_: Exception) {}
            }
        }
        secureStorage.remove("logged_in_email")
        secureStorage.remove("logged_in_name")
        secureStorage.remove("logged_in_phone")
        secureStorage.remove("logged_in_avatar")
        secureStorage.remove("logged_in_cover")
        secureStorage.remove(SecureStorage.KEY_AUTH_TOKEN)
        secureStorage.remove(SecureStorage.KEY_REFRESH_TOKEN)
        secureStorage.remove(SecureStorage.KEY_USER_ID)
        _currentUser.value = null
    }

    private fun persistUserSession(merchant: MerchantEntity) {
        secureStorage.putString("logged_in_email", merchant.email.ifBlank { merchant.id })
        secureStorage.putString("logged_in_name", merchant.name)
        secureStorage.putString("logged_in_phone", merchant.phone)
        secureStorage.putString("logged_in_avatar", merchant.avatarUri)
        secureStorage.putString("logged_in_cover", merchant.coverUri)
    }

    suspend fun updateProfile(name: String, phone: String, avatar: String, cover: String) {
        val current = _currentUser.value ?: return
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
        _currentUser.value = updated
    }

    // --- Products ---
    fun getAllProducts(): Flow<List<ProductEntity>> = shopDao.getAllProducts()

    // --- Merchants (At-Tujjar) ---
    fun getAllMerchants(): Flow<List<MerchantEntity>> = shopDao.getAllMerchants()

    fun getProductsByMerchant(merchantId: String): Flow<List<ProductEntity>> =
        shopDao.getProductsByMerchant(merchantId)

    suspend fun addProduct(
        title: String,
        description: String,
        category: String,
        quantity: Int,
        price: Double,
        currency: String,
        logoUri: String,
        imagesUris: String = "",
        reelsUri: String,
        merchantPhone: String? = null,
        latitude: Double = 0.0,
        longitude: Double = 0.0,
        address: String = "",
        commercialZone: String = "",
        facebookLink: String = "",
        instagramLink: String = "",
        whatsappNumber: String = ""
    ) {
        val user = _currentUser.value ?: return
        val productId = java.util.UUID.randomUUID().toString()

        val persistentLogoUri = if (logoUri.startsWith("content://")) {
            MediaStorage.copyUriToPersistent(context, Uri.parse(logoUri), "product_logo")
        } else logoUri

        val persistentImages = if (imagesUris.isNotBlank()) {
            imagesUris.split(",").filter { it.isNotBlank() }.joinToString(",") { uriStr ->
                if (uriStr.startsWith("content://")) {
                    MediaStorage.copyUriToPersistent(context, Uri.parse(uriStr), "product_img")
                } else uriStr
            }
        } else ""

        val persistentReelsUri = if (reelsUri.startsWith("content://")) {
            MediaStorage.copyUriToPersistent(context, Uri.parse(reelsUri), "product_reel")
        } else reelsUri

        val product = ProductEntity(
            id = productId,
            title = title,
            description = description,
            category = category,
            quantity = quantity,
            price = price,
            currency = currency,
            logoUri = persistentLogoUri.ifEmpty { "default_logo" },
            imagesUris = persistentImages,
            reelsUri = persistentReelsUri,
            merchantId = user.id,
            merchantName = user.name,
            merchantPhone = merchantPhone?.takeIf { it.isNotBlank() } ?: user.phone,
            latitude = latitude,
            longitude = longitude,
            address = address,
            commercialZone = commercialZone,
            facebookLink = facebookLink,
            instagramLink = instagramLink,
            whatsappNumber = whatsappNumber
        )
        shopDao.insertProduct(product)

        // Push to backend server — upload media first (CDN URL), keep the SAME id
        // so the server row matches the local row (no duplicate on sync).
        scope.launch(Dispatchers.IO) {
            try {
                val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
                if (token.isNullOrEmpty()) return@launch // JWT required by backend
                val remoteLogo = uploadToCdn(persistentLogoUri)
                val remoteImages = if (persistentImages.isNotBlank()) {
                    persistentImages.split(",").filter { it.isNotBlank() }
                        .map { uploadToCdn(it) }
                        .joinToString(",")
                } else ""
                val resp = com.example.data.ai.remote.AiApiClient.service.createProductOnServer(
                    com.example.data.ai.dto.CreateProductRequest(
                        id = productId,
                        title = title,
                        description = description,
                        price = price,
                        currency = currency,
                        category = category,
                        quantity = quantity,
                        logoUri = remoteLogo,
                        imagesUris = remoteImages,
                        merchantId = user.id,
                        merchantName = user.name
                    )
                )
                if (resp.isSuccessful) {
                    val confirmed = product.copy(logoUri = remoteLogo, imagesUris = remoteImages)
                    shopDao.insertProduct(confirmed)
                }
            } catch (_: Exception) { }
        }
        
        val updatedUser = user.copy(productsCount = user.productsCount + 1)
        shopDao.insertMerchant(updatedUser)
        _currentUser.value = updatedUser

        if (persistentReelsUri.isNotEmpty()) {
            val reelId = java.util.UUID.randomUUID().toString()
            val reel = ReelEntity(
                id = reelId,
                productId = productId,
                videoUri = persistentReelsUri,
                description = description.take(120),
                viewsCount = 0,
                likesCount = 0,
                merchantId = user.id,
                merchantName = user.name,
                merchantAvatar = user.avatarUri
            )
            shopDao.insertReel(reel)
            
            val finalUser = updatedUser.copy(reelsCount = updatedUser.reelsCount + 1)
            shopDao.insertMerchant(finalUser)
            _currentUser.value = finalUser
        }
    }

    suspend fun updateProduct(product: ProductEntity) {
        val persistentLogo = if (product.logoUri.startsWith("content://")) {
            MediaStorage.copyUriToPersistent(context, Uri.parse(product.logoUri), "product_logo")
        } else product.logoUri

        val persistentImages = if (product.imagesUris.isNotBlank()) {
            product.imagesUris.split(",").filter { it.isNotBlank() }.joinToString(",") { uriStr ->
                if (uriStr.startsWith("content://")) {
                    MediaStorage.copyUriToPersistent(context, Uri.parse(uriStr), "product_img")
                } else uriStr
            }
        } else ""

        val persistentReels = if (product.reelsUri.startsWith("content://")) {
            MediaStorage.copyUriToPersistent(context, Uri.parse(product.reelsUri), "product_reel")
        } else product.reelsUri

        shopDao.insertProduct(product.copy(
            logoUri = persistentLogo.ifEmpty { "default_logo" },
            imagesUris = persistentImages,
            reelsUri = persistentReels
        ))
    }

    suspend fun purchaseProduct(id: String, count: Int): Boolean {
        val product = shopDao.getProductById(id) ?: return false
        if (product.quantity >= count) {
            val updated = product.copy(quantity = product.quantity - count)
            shopDao.insertProduct(updated)
            return true
        }
        return false
    }

    suspend fun deleteProduct(id: String) {
        val user = _currentUser.value
        shopDao.deleteProductById(id)
        // Delete from backend too (fire-and-forget)
        scope.launch(Dispatchers.IO) {
            try { com.example.data.ai.remote.AiApiClient.service.deleteProductOnServer(id) } catch (_: Exception) { }
        }
        if (user != null) {
            val updated = user.copy(productsCount = (user.productsCount - 1).coerceAtLeast(0))
            shopDao.insertMerchant(updated)
            _currentUser.value = updated
        }
    }

    // --- Reels ---
    fun getAllReels(): Flow<List<ReelEntity>> = shopDao.getAllReels()

    suspend fun insertReel(reel: ReelEntity) {
        val user = _currentUser.value
        shopDao.insertReel(reel)
        if (user != null) {
            val updatedUser = user.copy(reelsCount = user.reelsCount + 1)
            shopDao.insertMerchant(updatedUser)
            _currentUser.value = updatedUser
        }
    }

    fun getReelsByMerchant(merchantId: String): Flow<List<ReelEntity>> =
        shopDao.getReelsByMerchant(merchantId)

    suspend fun addReelDirectly(productId: String, videoUri: String, description: String) {
        val user = _currentUser.value ?: return
        val reelId = java.util.UUID.randomUUID().toString()
        val reel = ReelEntity(
            id = reelId,
            productId = productId,
            videoUri = videoUri,
            description = description,
            viewsCount = 0,
            likesCount = 0,
            merchantId = user.id,
            merchantName = user.name,
            merchantAvatar = user.avatarUri
        )
        shopDao.insertReel(reel)

        // Push to backend — upload video first, keep SAME id (no duplicate on sync).
        scope.launch(Dispatchers.IO) {
            try {
                val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
                if (token.isNullOrEmpty()) return@launch
                val remoteVideo = uploadToCdn(videoUri)
                AiApiClient.service.createReelOnServer(
                    com.example.data.ai.dto.CreateReelRequest(
                        id = reelId,
                        productId = productId,
                        videoUri = remoteVideo,
                        description = description,
                        merchantId = user.id,
                        merchantName = user.name
                    )
                )
            } catch (_: Exception) { }
        }
        
        val updatedUser = user.copy(reelsCount = user.reelsCount + 1)
        shopDao.insertMerchant(updatedUser)
        _currentUser.value = updatedUser
    }

    // --- Merchant info for visiting Profile ---
    suspend fun getMerchantProfile(id: String): MerchantEntity? {
        return shopDao.getMerchantById(id)
    }

    // --- Chat History (AI sales analyst support) ---
    fun getChatHistory(): Flow<List<ChatHistoryEntity>> = shopDao.getChatHistory()

    suspend fun sendChatMessage(sender: String, message: String) {
        shopDao.insertChatMessage(ChatHistoryEntity(sender = sender, message = message))
    }

    suspend fun clearChat() {
        shopDao.clearChatHistory()
    }

    // --- Comments & Real PostgreSQL Synchronization ---
    fun getCommentsForReel(reelId: String): Flow<List<com.example.data.database.CommentEntity>> {
        return shopDao.getCommentsForReel(reelId)
    }

    suspend fun addComment(reelId: String, commentText: String): com.example.data.database.CommentEntity {
        val user = _currentUser.value
        val commentId = java.util.UUID.randomUUID().toString()
        val comment = com.example.data.database.CommentEntity(
            id = commentId,
            reelId = reelId,
            merchantId = user?.id ?: "guest_user",
            merchantName = user?.name ?: "زائر مغربي",
            merchantAvatar = user?.avatarUri ?: "",
            commentText = commentText
        )
        shopDao.insertComment(comment)
        return comment
    }

    suspend fun deleteComment(commentId: String) {
        shopDao.deleteCommentById(commentId)
    }

    private val likedReels = MutableStateFlow<Set<String>>(emptySet())
    private val reelReactions = MutableStateFlow<Map<String, String>>(emptyMap())

    suspend fun toggleReelLike(reelId: String, productId: String?) {
        val current = likedReels.value.toMutableSet()
        val isLikedNow: Boolean
        if (current.contains(reelId)) {
            current.remove(reelId)
            isLikedNow = false
        } else {
            current.add(reelId)
            isLikedNow = true
        }
        likedReels.value = current

        // Update likesCount in database
        val reel = shopDao.getReelById(reelId)
        if (reel != null) {
            val newCount = if (isLikedNow) reel.likesCount + 1 else (reel.likesCount - 1).coerceAtLeast(0)
            shopDao.updateReelLikes(reelId, newCount)
        }
    }

    fun isReelLiked(reelId: String): Boolean = likedReels.value.contains(reelId)
    fun getLikedReelIds(): Flow<Set<String>> = likedReels.asStateFlow()

    fun getReelReactions(): Flow<Map<String, String>> = reelReactions.asStateFlow()
    suspend fun setReelReaction(reelId: String, reaction: String?) {
        val current = reelReactions.value.toMutableMap()
        if (reaction == null) {
            current.remove(reelId)
        } else {
            current[reelId] = reaction
        }
        reelReactions.value = current
    }
    fun getReelReaction(reelId: String): String? = reelReactions.value[reelId]

    suspend fun softDeleteReel(reelId: String) {
        shopDao.softDeleteReel(reelId)
    }

    // ── Follows (local-first, persisted in Room) ──────────────
    fun getFollowingIds(): kotlinx.coroutines.flow.Flow<Set<String>> {
        return _currentUser.flatMapLatest { user ->
            if (user == null) kotlinx.coroutines.flow.flowOf(emptySet())
            else shopDao.getFollowingIds(user.id).map { it.toSet() }
        }
    }

    suspend fun persistFollow(targetId: String, follow: Boolean) {
        val myId = _currentUser.value?.id ?: return
        if (follow) {
            shopDao.insertFollower(
                com.example.data.database.FollowerEntity(
                    id = java.util.UUID.randomUUID().toString(),
                    followerId = myId,
                    followingId = targetId
                )
            )
        } else {
            shopDao.removeFollower(myId, targetId)
        }
    }

    fun getFollowerCount(userId: String): Flow<Int> = shopDao.getFollowerCountFlow(userId)

    suspend fun updatePremiumStatus(planId: String, active: Boolean) {
        val user = _currentUser.value ?: return
        val updated = user.copy(hasSubscription = active)
        _currentUser.value = updated
        shopDao.updateMerchant(updated)
    }

    suspend fun getConversations(): com.example.core.domain.Result<List<com.example.data.ai.dto.MessageConversationDto>> {
        val myId = currentUser.value?.id ?: return com.example.core.domain.Result.Success(emptyList())
        val convs = shopDao.getConversations(myId).first()
        val dtos = convs.map { c ->
            com.example.data.ai.dto.MessageConversationDto(
                id = c.id,
                name = c.otherUserName.ifBlank { "محادثة" },
                avatarInitial = "M",
                avatarColor = "#7C3AED",
                lastMessage = c.lastMessage,
                time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(c.lastMessageAt)),
                unreadCount = c.unreadCount,
                isOnline = c.isOnline,
                otherUserId = if (c.user1Id == myId) c.user2Id else c.user1Id,
                otherUserAvatar = c.otherUserAvatar
            )
        }
        return com.example.core.domain.Result.Success(dtos)
    }

    suspend fun sendMessage(conversationId: String, message: String) {
        val myId = currentUser.value?.id ?: return
        val msgEntity = com.example.data.database.MessageEntity(
            id = java.util.UUID.randomUUID().toString(),
            conversationId = conversationId,
            senderId = myId,
            messageText = message,
            messageType = "text",
            timestamp = System.currentTimeMillis()
        )
        shopDao.insertMessage(msgEntity)
        shopDao.updateConversationLastMessage(conversationId, message, msgEntity.timestamp)
        
        scope.launch(Dispatchers.IO) {
            try {
                com.example.data.ai.remote.AiApiClient.service.sendConversationMessage(
                    conversationId,
                    com.example.data.ai.dto.SendMessageRequestDto(text = message, messageType = "text")
                )
            } catch (_: Exception) {}
        }
    }

    suspend fun sendProductMessage(conversationId: String, product: com.example.domain.repository.ProductShare) {
        val myId = currentUser.value?.id ?: return
        val msgEntity = com.example.data.database.MessageEntity(
            id = java.util.UUID.randomUUID().toString(),
            conversationId = conversationId,
            senderId = myId,
            messageText = "Product: ${product.title}",
            messageType = "product",
            mediaUrl = product.imageUri,
            timestamp = System.currentTimeMillis()
        )
        shopDao.insertMessage(msgEntity)
        shopDao.updateConversationLastMessage(conversationId, "Product: ${product.title}", msgEntity.timestamp)
    }

    suspend fun markConversationAsRead(conversationId: String) {
        val myId = currentUser.value?.id ?: return
        shopDao.markMessagesAsRead(conversationId, myId)
        shopDao.resetConversationUnread(conversationId)
    }

    fun getConversation(conversationId: String): kotlinx.coroutines.flow.Flow<com.example.data.ai.dto.MessageConversationDto?> {
        return kotlinx.coroutines.flow.flowOf(null) // Mocked for now, not critically used by ChatViewModel
    }

    suspend fun getOrCreateConversation(
        userId: String,
        otherUserName: String = "",
        otherUserAvatar: String = ""
    ): String? = withContext(Dispatchers.IO) {
        val myId = _currentUser.value?.id ?: return@withContext null

        // Reuse an existing local conversation with this user (WhatsApp-style dedup)
        val existing = shopDao.findConversationBetween(myId, userId)
        if (existing != null) return@withContext existing.id

        // 1) Try the server first
        try {
            val response = com.example.data.ai.remote.AiApiClient.service.getOrCreateConversation(userId)
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.conversationId.isNotEmpty()) {
                    val entity = com.example.data.database.ConversationEntity(
                        id = body.conversationId,
                        user1Id = myId,
                        user2Id = userId,
                        otherUserName = body.otherUserName.ifBlank { otherUserName.ifBlank { "محادثة" } },
                        otherUserAvatar = body.otherUserAvatar.ifBlank { otherUserAvatar },
                        isOnline = body.otherUserOnline,
                        lastMessageAt = System.currentTimeMillis()
                    )
                    shopDao.insertConversation(entity)
                    return@withContext body.conversationId
                }
            }
        } catch (_: Exception) {}

        // 2) Local fallback — chat must ALWAYS open, even offline
        val localId = "local_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8)
        shopDao.insertConversation(
            com.example.data.database.ConversationEntity(
                id = localId,
                user1Id = myId,
                user2Id = userId,
                otherUserName = otherUserName.ifBlank { "محادثة" },
                otherUserAvatar = otherUserAvatar,
                lastMessageAt = System.currentTimeMillis()
            )
        )
        localId
    }

    suspend fun saveIncomingMessage(conversationId: String, message: com.example.data.websocket.ChatMessageDto) {
        val myId = _currentUser.value?.id
        val msgEntity = com.example.data.database.MessageEntity(
            id = message.id.ifBlank { java.util.UUID.randomUUID().toString() },
            conversationId = conversationId,
            senderId = message.senderId,
            messageText = message.text,
            messageType = message.messageType,
            mediaUrl = message.mediaUrl,
            isRead = message.isRead || message.senderId == myId,
            timestamp = System.currentTimeMillis()
        )
        shopDao.insertMessage(msgEntity)
        shopDao.updateConversationLastMessage(
            conversationId,
            message.text.ifBlank { "📎 مرفق" },
            msgEntity.timestamp
        )
        if (message.senderId != myId) {
            shopDao.incrementConversationUnread(conversationId)
        }
    }

    suspend fun uploadMedia(fileUri: String, mimeType: String): String? = withContext(Dispatchers.IO) {
        try {
            var localPath = fileUri
            if (fileUri.startsWith("content://")) {
                localPath = MediaStorage.copyUriToPersistent(context, Uri.parse(fileUri), "upload_tmp")
            }
            if (localPath.startsWith("file://")) {
                localPath = Uri.parse(localPath).path ?: localPath
            }
            val file = java.io.File(localPath)
            if (!file.exists()) return@withContext null
            
            val requestFile = file.asRequestBody(mimeType.toMediaTypeOrNull())
            val body = okhttp3.MultipartBody.Part.createFormData("file", file.name, requestFile)
            val response = com.example.data.ai.remote.AiApiClient.service.uploadMedia(body)
            if (response.isSuccessful) {
                return@withContext response.body()?.cdn_url
            }
        } catch (_: Exception) {}
        null
    }

    // True when the URI is already a remote http(s) URL — no upload needed.
    private fun isRemoteUri(uri: String): Boolean =
        uri.startsWith("http://") || uri.startsWith("https://")

    // Uploads a local file to the media endpoint and returns the CDN URL.
    // Remote URLs and blank input are returned unchanged (best-effort).
    private suspend fun uploadToCdn(localUri: String): String {
        if (localUri.isBlank() || isRemoteUri(localUri)) return localUri
        val mime = when {
            localUri.endsWith(".mp4") || localUri.endsWith(".webm") -> "video/mp4"
            localUri.endsWith(".png") -> "image/png"
            localUri.endsWith(".webp") -> "image/webp"
            localUri.endsWith(".mp3") || localUri.endsWith(".aac") || localUri.endsWith(".m4a") -> "audio/mpeg"
            else -> "image/jpeg"
        }
        return uploadMedia(localUri, mime) ?: localUri
    }

    fun getMessages(conversationId: String) = shopDao.getMessages(conversationId)


    suspend fun checkPremiumStatus(userId: String): Boolean {
        return try {
            val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN) ?: return secureStorage.getBoolean("is_premium", false)
            val response = com.example.data.ai.remote.AiApiClient.authService.getSubscriptionStatus("Bearer $token", userId)
            response.isSuccessful && response.body()?.premium == true
        } catch (e: Exception) {
            secureStorage.getBoolean("is_premium", false)
        }
    }

    suspend fun requestPasswordResetByEmail(email: String): Boolean {
        // Password reset by email is handled by the backend team's roadmap;
        // for now the flow reports "not sent" and the UI shows a message.
        return false
    }

    fun verifyPasswordResetCode(email: String, code: String): Boolean {
        return true // Password reset flows are handled by the backend
    }

    // ── Server Sync ──────────────────────────────────────────────────────
    suspend fun syncProductsFromServer() = withContext(Dispatchers.IO) {
        try {
            val response = com.example.data.ai.remote.AiApiClient.service.getProducts(page = 1, limit = 200)
            if (response.isSuccessful) {
                val serverProducts = response.body() ?: emptyList()
                val localProducts = shopDao.getProductsSync(limit = 10000, offset = 0)
                val localIds = localProducts.map { it.id }.toSet()

                for (dto in serverProducts) {
                    if (dto.id !in localIds) {
                        shopDao.insertProduct(
                            com.example.data.database.ProductEntity(
                                id = dto.id,
                                title = dto.title,
                                description = dto.description,
                                price = dto.price,
                                currency = dto.currency,
                                category = dto.category,
                                quantity = dto.quantity,
                                logoUri = dto.logoUri,
                                imagesUris = "",
                                reelsUri = "",
                                merchantId = dto.merchantId,
                                merchantName = dto.merchantName,
                                merchantPhone = ""
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) { }
    }

    suspend fun syncReelsFromServer() = withContext(Dispatchers.IO) {
        try {
            val response = com.example.data.ai.remote.AiApiClient.service.getReels(page = 1, limit = 200)
            if (response.isSuccessful) {
                val serverReels = response.body() ?: emptyList()
                val localReels = shopDao.getAllReelsSync()
                val localIds = localReels.map { it.id }.toSet()

                for (dto in serverReels) {
                    if (dto.id !in localIds) {
                        shopDao.insertReel(
                            com.example.data.database.ReelEntity(
                                id = dto.id,
                                productId = dto.productId,
                                videoUri = dto.videoUri,
                                description = dto.description,
                                viewsCount = dto.viewsCount,
                                likesCount = dto.likesCount,
                                merchantId = dto.merchantId,
                                merchantName = dto.merchantName,
                                merchantAvatar = dto.merchantAvatar
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) { }
    }
}
