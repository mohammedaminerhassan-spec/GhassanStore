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
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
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
                    404 -> LoginResult.USER_NOT_FOUND
                    409 -> LoginResult.GOOGLE_ACCOUNT
                    else -> LoginResult.NETWORK_ERROR
                }
            }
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
        } catch (_: Exception) {
            return@withContext SignupResult.NETWORK_ERROR
        }
    }

    suspend fun performGoogleLogin(idToken: String, email: String, name: String, avatarUrl: String): Boolean {
        if (idToken.isBlank()) return false
        return try {

            val response = authApiService.googleLogin(GoogleLoginRequestDto(idToken, email, name, avatarUrl))
            val googleBody = response.body()
            if (response.isSuccessful && googleBody != null && !googleBody.token.isNullOrEmpty()) {
                applyBackendSession(googleBody)
                true
            } else {
                false
            }
        } catch (e: Exception) {
            false
        }
    }

    suspend fun performFacebookLogin(firebaseIdToken: String): Boolean {
        if (firebaseIdToken.isBlank()) return false
        return try {
            val firebaseResponse = try {
                authApiService.firebaseLogin(
                    com.example.data.ai.remote.FirebaseLoginRequestDto(firebaseIdToken)
                )
            } catch (_: Exception) { null }
            val fbBody = firebaseResponse?.body()
            if (firebaseResponse?.isSuccessful == true && fbBody != null && !fbBody.token.isNullOrEmpty()) {
                applyBackendSession(fbBody)
                return true
            }
            val response = authApiService.facebookLogin(
                com.example.data.ai.remote.FacebookLoginRequestDto(firebaseIdToken)
            )
            val legacyBody = response.body()
            if (response.isSuccessful && legacyBody != null && !legacyBody.token.isNullOrEmpty()) {
                applyBackendSession(legacyBody)
                true
            } else {
                false
            }
        } catch (e: Exception) {
            false
        }
    }

    private suspend fun applyBackendSession(response: LoginResponseDto) {
        applySession(response.token, response.refreshToken, response.user)
    }

    private suspend fun applySession(token: String, refreshToken: String?, user: UserDto?) {
        val email = user?.email?.trim()?.lowercase() ?: ""
        val phone = user?.phone ?: ""

        val canonicalId = user?.id?.takeIf { it.isNotBlank() } ?: email.ifBlank { phone }
        if (canonicalId.isEmpty()) return

        try {
            if (token.isNotEmpty()) {
                secureStorage.putString(SecureStorage.KEY_AUTH_TOKEN, token)
                com.example.data.ai.remote.TokenStore.setToken(token)
                if (!refreshToken.isNullOrEmpty()) {
                    secureStorage.putString(SecureStorage.KEY_REFRESH_TOKEN, refreshToken)
                }
                secureStorage.putString(SecureStorage.KEY_USER_ID, canonicalId)
            }

            secureStorage.putString(StorageKeys.LOGGED_IN_EMAIL, email)
            secureStorage.putString(StorageKeys.LOGGED_IN_NAME, user?.name ?: "")
            secureStorage.putString(StorageKeys.LOGGED_IN_PHONE, phone)
            secureStorage.putString(StorageKeys.LOGGED_IN_AVATAR, user?.resolvedAvatar ?: "")
        } catch (e: Exception) {
            android.util.Log.e("AuthStore", "Failed to persist session in secureStorage (keystore error)", e)
            if (token.isNotEmpty()) {
                com.example.data.ai.remote.TokenStore.setToken(token)
            }
        }

        val isGoogle = user?.authProvider == "google" || user?.isGoogleAccount == true
        val existing = shopDao.getMerchantById(canonicalId)
        val merchant = if (existing != null) {
            existing.copy(
                name = user?.name?.takeIf { it.isNotBlank() } ?: existing.name,
                phone = phone.ifEmpty { existing.phone },
                avatarUri = user?.resolvedAvatar?.takeIf { it.isNotBlank() } ?: existing.avatarUri,
                isGoogleAccount = isGoogle
            )
        } else {
            MerchantEntity(
                id = canonicalId,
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
        session.setCurrentUser(merchant)
    }

    suspend fun demoLogin(): LoginResult = withContext(Dispatchers.IO) {
        if (!com.example.core.common.DemoConfig.isDemoAllowed()) return@withContext LoginResult.NETWORK_ERROR
        try {
            val demoId = com.example.core.common.DemoConfig.MERCHANT_ID
            val merchant = MerchantEntity(
                id = demoId,
                name = "متجر تجريبي",
                phone = "0600000000",
                email = "demo@ghassanstore.ma",
                avatarUri = "",
                coverUri = "",
                followersCount = 128,
                productsCount = 0,
                reelsCount = 0,
                isVerified = true
            )
            secureStorage.putString(SecureStorage.KEY_AUTH_TOKEN, com.example.core.common.DemoConfig.TOKEN)
            com.example.data.ai.remote.TokenStore.setToken(com.example.core.common.DemoConfig.TOKEN)
            secureStorage.putString(SecureStorage.KEY_USER_ID, merchant.id)
            secureStorage.putString(StorageKeys.LOGGED_IN_EMAIL, merchant.email)
            secureStorage.putString(StorageKeys.LOGGED_IN_NAME, merchant.name)
            secureStorage.putString(StorageKeys.LOGGED_IN_PHONE, merchant.phone)
            secureStorage.putString(StorageKeys.LOGGED_IN_AVATAR, "")
            shopDao.insertMerchant(merchant)
            session.setCurrentUser(merchant)
            seedDemoCatalog(merchant)
            LoginResult.SUCCESS
        } catch (_: Exception) {
            LoginResult.NETWORK_ERROR
        }
    }

    private suspend fun seedDemoCatalog(owner: MerchantEntity) {
        val mine = listOf(
            DemoProduct("demo-p1", "قفطان مغربي فاخر", "قفطان تقليدي مطرز يدويًا بخيوط ذهبية", "Fashion", 12, 1299.0),
            DemoProduct("demo-p2", "زيت أركان طبيعي", "زيت أركان أصلي من سوس ماسة", "Beauty", 30, 189.0),
            DemoProduct("demo-p3", "ساعة يد جلدية", "ساعة أنيقة بحزام جلد طبيعي", "Accessories", 8, 549.0),
            DemoProduct("demo-p4", "حقيبة جلد طبيعي", "حقيبة يد نسائية من الجلد الحر", "Fashion", 15, 799.0),
            DemoProduct("demo-p5", "عسل حر جبلي", "عسل جبلي حر من الأطلس المتوسط", "Food", 25, 249.0)
        )
        val others = listOf(
            DemoProduct("demo-p6", "هاتف ذكي", "هاتف بمواصفات عالية وذاكرة كبيرة", "Electronics", 10, 3499.0, "متجر التقنية", "0688888888"),
            DemoProduct("demo-p7", "حذاء رياضي", "حذاء مريح للجري اليومي", "Fashion", 20, 899.0, "سبور ستار", "0677777777"),
            DemoProduct("demo-p8", "عطر عود ملكي", "عطر شرقي فاخر بثبات عالي", "Beauty", 18, 649.0, "دار العود", "0666666666")
        )
        (mine.map { it to owner } + others.map { it to null }).forEach { (d, o) ->
            shopDao.insertProduct(
                ProductEntity(
                    id = d.id,
                    title = d.title,
                    description = d.description,
                    category = d.category,
                    quantity = d.quantity,
                    price = d.price,
                    currency = "MAD",
                    logoUri = "https://picsum.photos/seed/${d.id}/600/600",
                    reelsUri = "",
                    merchantId = o?.id ?: "demo-other",
                    merchantName = o?.name ?: d.sellerName,
                    merchantPhone = o?.phone ?: d.sellerPhone,
                    likes = (20..400).random(),
                    rating = 4.5f
                )
            )
        }
        val reels = listOf(
            Triple("demo-r1", "جولة في متجري الجديد ✨", "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/ForBiggerBlazes.mp4"),
            Triple("demo-r2", "طريقة استعمال زيت الأركان 💧", "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/ForBiggerEscapes.mp4")
        )
        reels.forEachIndexed { i, (id, desc, video) ->
            shopDao.insertReel(
                ReelEntity(
                    id = id,
                    productId = mine[i % mine.size].id,
                    videoUri = video,
                    thumbnailUri = "https://picsum.photos/seed/$id/400/700",
                    description = desc,
                    viewsCount = 1200 + i * 800,
                    likesCount = 150 + i * 90,
                    merchantId = owner.id,
                    merchantName = owner.name,
                    merchantAvatar = ""
                )
            )
        }
    }

    private data class DemoProduct(
        val id: String,
        val title: String,
        val description: String,
        val category: String,
        val quantity: Int,
        val price: Double,
        val sellerName: String = "متجر تجريبي",
        val sellerPhone: String = "0600000000"
    )

    suspend fun fetchMe(): UserDto? {
        return try {
            val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN) ?: return null
            val response = authApiService.getMe("Bearer $token")
            if (response.isSuccessful) response.body()?.user else null
        } catch (e: Exception) {
            null
        }
    }

    suspend fun deleteAccount(): Boolean {
        return try {
            val response = authApiService.deleteAccount()
            if (response.isSuccessful) {
                session.wipeLocalData()
                true
            } else false
        } catch (_: Exception) {
            false
        }
    }

    fun logout() {
        val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
        val refresh = secureStorage.getString(SecureStorage.KEY_REFRESH_TOKEN)
        if (!token.isNullOrBlank()) {
            appScope.launch {
                try {
                    authApiService.logout(
                        "Bearer $token",
                        com.example.data.ai.remote.LogoutRequestDto(
                            refresh_token = refresh ?: ""
                        )
                    )
                } catch (_: Exception) {}
            }
        }

        session.clearSessionLocal()
    }

    private fun persistUserSession(merchant: MerchantEntity) {
        try {
            secureStorage.putString(SecureStorage.KEY_USER_ID, merchant.id)
            secureStorage.putString(StorageKeys.LOGGED_IN_EMAIL, merchant.email.ifBlank { merchant.id })
            secureStorage.putString(StorageKeys.LOGGED_IN_NAME, merchant.name)
            secureStorage.putString(StorageKeys.LOGGED_IN_PHONE, merchant.phone)
            secureStorage.putString(StorageKeys.LOGGED_IN_AVATAR, merchant.avatarUri)
            secureStorage.putString(StorageKeys.LOGGED_IN_COVER, merchant.coverUri)
        } catch (e: Exception) {
            android.util.Log.e("AuthStore", "session persist failed for ${merchant.id}", e)
        }
    }

    suspend fun updateProfile(name: String, phone: String, avatar: String, cover: String) {
        val current = session.currentUserValue() ?: return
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
        } catch (_: Exception) {

            false
        }
    }

    suspend fun requestPasswordResetByEmail(email: String): Boolean {
        return try {
            authApiService
                .requestPasswordReset(com.example.data.ai.remote.PasswordResetRequestDto(email))
                .isSuccessful
        } catch (_: Exception) {
            false
        }
    }

    suspend fun verifyPasswordResetCode(email: String, code: String): Boolean {
        return try {
            authApiService
                .verifyResetCode(com.example.data.ai.remote.VerifyResetCodeRequestDto(email, code))
                .isSuccessful
        } catch (_: Exception) {
            false
        }
    }
}
