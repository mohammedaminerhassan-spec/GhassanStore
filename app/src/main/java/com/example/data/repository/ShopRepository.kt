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
import androidx.room.withTransaction
import com.example.data.media.MediaStorage
import com.example.core.security.SecureStorage
import com.example.core.security.StorageKeys
import com.example.core.util.MediaUtils
import com.example.data.ai.remote.GoogleLoginRequestDto
import com.example.data.ai.remote.LoginRequestDto
import com.example.data.ai.remote.LoginResponseDto
import com.example.data.ai.remote.RegisterRequestDto
import com.example.data.ai.remote.UserDto
import com.example.core.common.ApplicationScope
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
enum class SignupResult { SUCCESS, INVALID_GMAIL, ALREADY_EXISTS, WEAK_PASSWORD, NETWORK_ERROR }

@Singleton
class ShopRepository @Inject constructor(
    private val context: Context,
    private val shopDao: ShopDao,
    private val secureStorage: SecureStorage,

    @ApplicationScope private val appScope: CoroutineScope,
    private val aiApiService: com.example.data.ai.remote.AiApiService,
    private val authApiService: com.example.data.ai.remote.AuthApiService,
    private val moderationService: com.example.data.ai.remote.AiContentModerationService,
    private val payPalService: com.example.data.ai.remote.PayPalApiService,
    private val chatWsClient: com.example.data.websocket.ChatWebSocketClient? = null,

    private val draftRepository: DraftRepository,
    private val engagementRepository: EngagementRepository,
    private val ordersRepository: OrdersRepository
) {

    private val scope: CoroutineScope get() = appScope
    private val _currentUser = MutableStateFlow<MerchantEntity?>(null)
    val currentUser: StateFlow<MerchantEntity?> = _currentUser.asStateFlow()

    init {

        com.example.data.ai.remote.TokenStore.bind(secureStorage)

        val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN, null)
        val loggedInUserId = secureStorage.getString(SecureStorage.KEY_USER_ID, null)
        val loggedInEmail = secureStorage.getString(StorageKeys.LOGGED_IN_EMAIL, null)
        val loggedInName = secureStorage.getString(StorageKeys.LOGGED_IN_NAME, null)
        val canonicalId = loggedInUserId?.takeIf { it.isNotBlank() }
        if (!token.isNullOrBlank() && !canonicalId.isNullOrBlank() && !loggedInName.isNullOrBlank()) {
            val phone = secureStorage.getString(StorageKeys.LOGGED_IN_PHONE, "") ?: ""
            val avatar = secureStorage.getString(StorageKeys.LOGGED_IN_AVATAR, "") ?: ""
            val cover = secureStorage.getString(StorageKeys.LOGGED_IN_COVER, "") ?: ""
            _currentUser.value = MerchantEntity(
                id = canonicalId,
                name = loggedInName,
                phone = phone,
                email = loggedInEmail ?: "",
                avatarUri = avatar,
                coverUri = cover,
                followersCount = 0,
                productsCount = 0,
                reelsCount = 0
            )
            scope.launch {
                val existing = shopDao.getMerchantById(canonicalId)
                if (existing != null) _currentUser.value = existing
            }
        } else {
            _currentUser.value = null

            if (!token.isNullOrBlank() && canonicalId.isNullOrBlank()) {
                secureStorage.remove(SecureStorage.KEY_AUTH_TOKEN)
                secureStorage.remove(SecureStorage.KEY_REFRESH_TOKEN)
            }
            if (token.isNullOrBlank() || canonicalId.isNullOrBlank()) {
                secureStorage.remove(StorageKeys.LOGGED_IN_EMAIL)
                secureStorage.remove(StorageKeys.LOGGED_IN_NAME)
                secureStorage.remove(StorageKeys.LOGGED_IN_PHONE)
                secureStorage.remove(StorageKeys.LOGGED_IN_AVATAR)
                secureStorage.remove(StorageKeys.LOGGED_IN_COVER)
                secureStorage.remove(SecureStorage.KEY_USER_ID)
            }
        }

    }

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
                com.example.data.ai.remote.LoginRequestDto(clean, password)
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
                com.example.data.ai.remote.RegisterRequestDto(name, cleanEmail, phone.trim(), password)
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

    private fun parseErrorCode(response: retrofit2.Response<*>): String {
        return try {
            response.errorBody()?.use { body ->
                val json = org.json.JSONObject(body.string())

                json.optString("error").ifEmpty { json.optString("code") }
            } ?: ""
        } catch (e: Exception) {
            ""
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
        _currentUser.value = merchant
    }

    /**
     * TEMPORARY testing backdoor — full offline demo session, no server.
     * Gated by DemoConfig.ENABLED. DELETE before any store release.
     * Session survives restart: same SecureStorage keys the init block reads.
     */
    suspend fun demoLogin(): LoginResult = withContext(Dispatchers.IO) {
        if (!com.example.core.common.DemoConfig.ENABLED) return@withContext LoginResult.NETWORK_ERROR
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
            _currentUser.value = merchant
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
                wipeLocalData()
                true
            } else false
        } catch (_: Exception) {
            false
        }
    }

    private fun clearSessionLocal() {
        scope.launch(Dispatchers.IO) { try { shopDao.clearAllData() } catch (_: Exception) {} }
        try { draftRepository.clear() } catch (_: Exception) {}
        try { engagementRepository.clearForLogout() } catch (_: Exception) {}
        try { ordersRepository.clearAll() } catch (_: Exception) {}
        try {
            val wm = androidx.work.WorkManager.getInstance(context)
            wm.cancelAllWorkByTag("periodic_sync")
            wm.cancelAllWorkByTag("manual_sync")
            wm.cancelAllWorkByTag("sync_on_boot")
            wm.cancelAllWorkByTag("sync_on_connectivity")
        } catch (_: Exception) {}

        try { com.google.firebase.messaging.FirebaseMessaging.getInstance().deleteToken() } catch (_: Exception) {}
        secureStorage.remove(StorageKeys.LOGGED_IN_EMAIL)
        secureStorage.remove(StorageKeys.LOGGED_IN_NAME)
        secureStorage.remove(StorageKeys.LOGGED_IN_PHONE)
        secureStorage.remove(StorageKeys.LOGGED_IN_AVATAR)
        secureStorage.remove(StorageKeys.LOGGED_IN_COVER)
        secureStorage.remove(SecureStorage.KEY_AUTH_TOKEN)
        secureStorage.remove(SecureStorage.KEY_REFRESH_TOKEN)
        secureStorage.remove(SecureStorage.KEY_USER_ID)
        com.example.data.ai.remote.TokenStore.clearToken()
        com.example.data.calls.CallSignaling.stop()

        try { chatWsClient?.disconnect() } catch (_: Exception) {}

        try { context.getSharedPreferences("ghassanstore_cursor", android.content.Context.MODE_PRIVATE).edit().clear().apply() } catch (_: Exception) {}

        try { com.google.firebase.auth.FirebaseAuth.getInstance().signOut() } catch (_: Exception) {}
        _currentUser.value = null
    }

    private suspend fun wipeLocalData() {
        clearSessionLocal()
    }

    fun logout() {

        val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
        val refresh = secureStorage.getString(SecureStorage.KEY_REFRESH_TOKEN)
        if (!token.isNullOrBlank()) {
            scope.launch {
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

        clearSessionLocal()
    }

    private fun persistUserSession(merchant: MerchantEntity) {
        secureStorage.putString(SecureStorage.KEY_USER_ID, merchant.id)
        secureStorage.putString(StorageKeys.LOGGED_IN_EMAIL, merchant.email.ifBlank { merchant.id })
        secureStorage.putString(StorageKeys.LOGGED_IN_NAME, merchant.name)
        secureStorage.putString(StorageKeys.LOGGED_IN_PHONE, merchant.phone)
        secureStorage.putString(StorageKeys.LOGGED_IN_AVATAR, merchant.avatarUri)
        secureStorage.putString(StorageKeys.LOGGED_IN_COVER, merchant.coverUri)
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

    fun getAllProducts(): Flow<List<ProductEntity>> = shopDao.getAllProducts()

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
        whatsappNumber: String = "",
        barcodeValue: String = "",
        barcodeImageUri: String = "",
        barcodeType: String = ""
    ) = withContext(Dispatchers.IO) {
        val user = _currentUser.value ?: return@withContext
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

        val persistentBarcodeUri = if (barcodeImageUri.startsWith("content://") || barcodeImageUri.startsWith("file://")) {
            MediaStorage.copyUriToPersistent(context, Uri.parse(barcodeImageUri), "product_barcode")
        } else barcodeImageUri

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
            whatsappNumber = whatsappNumber,
            barcodeValue = barcodeValue,
            barcodeImageUri = persistentBarcodeUri,
            barcodeType = barcodeType
        )

        scope.launch(Dispatchers.IO) {
            var confirmed = false
            try {
                val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
                if (token.isNullOrEmpty()) return@launch
                val remoteLogo = uploadToCdn(persistentLogoUri)
                val remoteImages = if (persistentImages.isNotBlank()) {
                    persistentImages.split(",").filter { it.isNotBlank() }
                        .map { uploadToCdn(it) }
                        .joinToString(",")
                } else ""
                val remoteBarcode = if (persistentBarcodeUri.isNotBlank()) uploadToCdn(persistentBarcodeUri) else ""

                fun isServerUrl(u: String): Boolean {
                    if (u.isBlank()) return true
                    return u.startsWith("http://") || u.startsWith("https://") ||
                        u.startsWith("/uploads/") || u.startsWith("/api/v1/media/")
                }
                val logoOk = isServerUrl(remoteLogo)
                val imagesOk = remoteImages.split(",").filter { it.isNotBlank() }.all { isServerUrl(it) }
                val barcodeOk = isServerUrl(remoteBarcode)
                if (!logoOk || !imagesOk || !barcodeOk) {

                    throw IllegalStateException("media upload failed")
                }
                val resp = aiApiService.createProductOnServer(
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
                        merchantName = user.name,
                        latitude = latitude,
                        longitude = longitude,
                        address = address,
                        commercialZone = commercialZone,
                        facebookLink = facebookLink,
                        instagramLink = instagramLink,
                        whatsappNumber = whatsappNumber,
                        barcodeValue = barcodeValue,
                        barcodeImageUri = remoteBarcode,
                        barcodeType = barcodeType
                    )
                )
                if (resp.isSuccessful) {

                    val confirmedRow = product.copy(logoUri = remoteLogo, imagesUris = remoteImages, barcodeImageUri = remoteBarcode).resolved()
                    shopDao.insertProduct(confirmedRow)
                    confirmed = true
                }
            } catch (_: Exception) { }

            if (!confirmed) {
                try {
                    val pendingId = "local_" + productId.replace("-", "").take(12)
                    shopDao.insertProduct(product.copy(id = pendingId))
                } catch (_: Exception) { }
            }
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

    suspend fun updateProduct(product: ProductEntity) = withContext(Dispatchers.IO) {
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
        val db = com.example.data.database.ShopDatabase.getDatabase(context)
        return try {
            db.withTransaction {
                val product = shopDao.getProductById(id) ?: return@withTransaction false
                if (product.quantity >= count) {
                    val updated = product.copy(quantity = product.quantity - count)
                    shopDao.insertProduct(updated)

                    return@withTransaction true
                }
                return@withTransaction false
            }
        } catch (_: Exception) { false }
    }

    suspend fun fetchProductById(productId: String): com.example.data.database.ProductEntity? {
        if (productId.isBlank()) return null
        shopDao.getProductById(productId)?.let { return it }
        return try {
            val response = aiApiService.getProductById(productId)
            if (!response.isSuccessful) return null
            val dto = response.body() ?: return null
            if (dto.id.isBlank()) return null
            val entity = com.example.data.database.ProductEntity(
                id = dto.id,
                title = dto.title,
                description = dto.description,
                price = dto.price,
                currency = dto.currency,
                category = dto.category,
                quantity = dto.quantity,
                logoUri = dto.logoUri,
                imagesUris = dto.imagesUris,
                reelsUri = "",
                merchantId = dto.merchantId,
                merchantName = dto.merchantName,
                merchantPhone = dto.merchantPhone,
                likes = dto.likes,
                rating = dto.rating,
                dateAdded = if (dto.dateAdded != 0L) dto.dateAdded else System.currentTimeMillis(),
                latitude = dto.latitude,
                longitude = dto.longitude,
                address = dto.address,
                commercialZone = dto.commercialZone,
                facebookLink = dto.facebookLink,
                instagramLink = dto.instagramLink,
                whatsappNumber = dto.whatsappNumber,
                barcodeValue = dto.barcodeValue,
                barcodeImageUri = dto.barcodeImageUri,
                barcodeType = dto.barcodeType
            ).resolved()
            shopDao.insertProduct(entity)
            entity
        } catch (_: Exception) { null }
    }

    suspend fun deleteProduct(id: String) {
        val user = _currentUser.value

        val deletedOnServer = try {
            aiApiService.deleteProductOnServer(id).isSuccessful
        } catch (_: Exception) { false }
        if (!deletedOnServer) {

            return
        }
        shopDao.deleteProductById(id)
        if (user != null) {
            val updated = user.copy(productsCount = (user.productsCount - 1).coerceAtLeast(0))
            shopDao.insertMerchant(updated)
            _currentUser.value = updated
        }
    }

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

        scope.launch(Dispatchers.IO) {
            try {
                val token = secureStorage.getString(SecureStorage.KEY_AUTH_TOKEN)
                if (token.isNullOrEmpty()) return@launch
                val remoteVideo = uploadToCdn(videoUri)
                aiApiService.createReelOnServer(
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

    suspend fun getMerchantProfile(id: String): MerchantEntity? {
        return shopDao.getMerchantById(id)
    }

    fun getChatHistory(): Flow<List<ChatHistoryEntity>> = shopDao.getChatHistory()

    suspend fun sendChatMessage(sender: String, message: String) {
        shopDao.insertChatMessage(ChatHistoryEntity(sender = sender, message = message))
    }

    suspend fun clearChat() {
        shopDao.clearChatHistory()
    }

    fun getCommentsForReel(reelId: String): Flow<List<com.example.data.database.CommentEntity>> {
        return shopDao.getCommentsForReel(reelId)
    }

    suspend fun syncCommentsFromServer(reelId: String) {
        try {
            val resp = aiApiService.getReelComments(reelId)
            if (!resp.isSuccessful) return
            val body = resp.body() ?: return
            for (dto in body.comments) {
                val existing = shopDao.getCommentById(dto.id)
                if (existing == null) {
                    shopDao.insertComment(
                        com.example.data.database.CommentEntity(
                            id = dto.id,
                            reelId = dto.reelId,
                            merchantId = dto.merchantId,
                            merchantName = dto.merchantName,
                            merchantAvatar = MediaUtils.resolveMediaUrl(dto.merchantAvatar),
                            commentText = dto.text,
                            imageUrl = MediaUtils.resolveMediaUrl(dto.imageUrl),
                            timestamp = if (dto.timestamp != 0L) dto.timestamp else System.currentTimeMillis()
                        )
                    )
                }
            }
        } catch (_: Exception) {}
    }

    suspend fun addComment(reelId: String, commentText: String, imageUri: android.net.Uri? = null): com.example.data.database.CommentEntity {
        val user = _currentUser.value
        val commentId = java.util.UUID.randomUUID().toString()
        var uploadedImageUrl = ""
        if (imageUri != null) {
            try {
                val raw = uploadToCdn(imageUri.toString())

                uploadedImageUrl = if (raw.startsWith("http://") || raw.startsWith("https://") ||
                    raw.startsWith("/uploads/") || raw.startsWith("/api/v1/media/")) raw else ""
                if (uploadedImageUrl.isBlank()) {
                    android.util.Log.w("ShopRepo", "comment image upload failed (not a server URL) reel=$reelId")
                }
            } catch (e: Exception) {
                android.util.Log.w("ShopRepo", "comment image upload exception reel=$reelId", e)
                uploadedImageUrl = ""
            }
        }
        val comment = com.example.data.database.CommentEntity(
            id = commentId,
            reelId = reelId,
            merchantId = user?.id ?: "guest_user",
            merchantName = user?.name ?: "زائر مغربي",
            merchantAvatar = user?.avatarUri ?: "",
            commentText = commentText,
            imageUrl = uploadedImageUrl
        )
        shopDao.insertComment(comment)

        scope.launch(Dispatchers.IO) {
            try {
                val resp = aiApiService.addReelComment(
                    reelId,
                    com.example.data.ai.dto.ReelCommentRequestDto(text = commentText, image_url = uploadedImageUrl)
                )
                if (resp.isSuccessful) {
                    val body = resp.body()
                    if (body != null && body.id.isNotBlank()) {
                        try { shopDao.deleteCommentById(commentId) } catch (_: Exception) {}
                        try {
                            shopDao.insertComment(
                                com.example.data.database.CommentEntity(
                                    id = body.id,
                                    reelId = body.reelId.ifBlank { reelId },
                                    merchantId = body.merchantId.ifBlank { user?.id ?: "guest_user" },
                                    merchantName = body.merchantName.ifBlank { user?.name ?: "زائر مغربي" },
                                    merchantAvatar = MediaUtils.resolveMediaUrl(body.merchantAvatar.ifBlank { user?.avatarUri ?: "" }),
                                    commentText = body.text.ifBlank { commentText },
                                    imageUrl = MediaUtils.resolveMediaUrl(body.imageUrl.ifBlank { uploadedImageUrl }),
                                    timestamp = if (body.timestamp != 0L) body.timestamp else System.currentTimeMillis()
                                )
                            )
                        } catch (_: Exception) {

                            try { shopDao.insertComment(comment) } catch (_: Exception) {}
                        }
                    } else {
                        android.util.Log.w("ShopRepo", "addReelComment parse failed (empty id) reel=$reelId")
                    }
                } else {
                    android.util.Log.w("ShopRepo", "addReelComment HTTP ${resp.code()} reel=$reelId")
                }
            } catch (e: Exception) {
                android.util.Log.w("ShopRepo", "addReelComment exception reel=$reelId", e)
            }
        }
        return comment
    }

    suspend fun deleteComment(commentId: String) {

        val reelId = try { shopDao.getCommentById(commentId)?.reelId.orEmpty() } catch (_: Exception) { "" }
        if (reelId.isNotBlank()) {
            try { aiApiService.deleteReelComment(reelId, commentId) } catch (_: Exception) { }
        }
        shopDao.deleteCommentById(commentId)
    }

    private val likedReels = MutableStateFlow<Set<String>>(emptySet())
    private val reelReactions = MutableStateFlow<Map<String, String>>(emptyMap())

    suspend fun toggleReelLike(reelId: String, productId: String?, isLikedNow: Boolean? = null) {
        val liked: Boolean = if (isLikedNow != null) {
            val current = likedReels.value.toMutableSet()
            if (isLikedNow) current.add(reelId) else current.remove(reelId)
            likedReels.value = current
            isLikedNow
        } else {
            val current = likedReels.value.toMutableSet()
            val next: Boolean
            if (current.contains(reelId)) {
                current.remove(reelId)
                next = false
            } else {
                current.add(reelId)
                next = true
            }
            likedReels.value = current
            next
        }

        val reel = shopDao.getReelById(reelId)
        if (reel != null) {
            val newCount = if (liked) reel.likesCount + 1 else (reel.likesCount - 1).coerceAtLeast(0)
            shopDao.updateReelLikes(reelId, newCount)
        }

        scope.launch(Dispatchers.IO) {
            try {
                val resp = aiApiService.likeReel(
                    reelId,
                    com.example.data.ai.dto.ReelLikeRequestDto(liked = liked)
                )
                val serverCount = resp.body()?.likesCount
                if (resp.isSuccessful && serverCount != null) {
                    shopDao.updateReelLikes(reelId, serverCount)
                }
            } catch (_: Exception) {}
        }
    }

    suspend fun reportReelView(reelId: String): Boolean = withContext(Dispatchers.IO) {
        if (reelId.isBlank()) return@withContext false
        return@withContext try {
            val resp = aiApiService.reportReelView(reelId)
            if (resp.isSuccessful) {
                val local = shopDao.getReelById(reelId)
                if (local != null) shopDao.updateReelViews(reelId, local.viewsCount + 1)
                true
            } else false
        } catch (_: Exception) { false }
    }

    private fun parseCursorHeaders(headers: okhttp3.Headers): Pair<String?, Boolean> {
        val next = (headers["X-Next-Cursor"] ?: headers["x-next-cursor"])?.takeIf { it.isNotBlank() }
        val hasMoreRaw = headers["X-Has-More"] ?: headers["x-has-more"]
        val hasMore = when {
            hasMoreRaw != null -> hasMoreRaw.equals("true", ignoreCase = true)
            else -> next != null
        }
        return next to hasMore
    }

    private fun prefs(): SharedPreferences =
        context.getSharedPreferences("ghassanstore_cursor", Context.MODE_PRIVATE)

    fun getStoredCursor(feed: String): String? =
        try { prefs().getString("cursor_$feed", null)?.takeIf { it.isNotBlank() } } catch (_: Exception) { null }

    fun storeCursor(feed: String, cursor: String?) {
        try {
            prefs().edit().apply {
                if (cursor.isNullOrBlank()) remove("cursor_$feed") else putString("cursor_$feed", cursor)
            }.apply()
        } catch (_: Exception) {}
    }

    fun productPagingSource(query: String): androidx.paging.PagingSource<Int, com.example.data.database.ProductEntity> {
        val q = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return shopDao.pagingSearch(q)
    }

    suspend fun upsertNetworkProducts(dtos: List<com.example.data.ai.dto.ProductSyncDto>) = withContext(Dispatchers.IO) {
        if (dtos.isEmpty()) return@withContext
        try {
            val db = com.example.data.database.ShopDatabase.getDatabase(context)
            db.withTransaction {
                for (dto in dtos) {
                    if (dto.id.isBlank()) continue
                    shopDao.insertProduct(
                        com.example.data.database.ProductEntity(
                            id = dto.id, title = dto.title, description = dto.description,
                            price = dto.price, currency = dto.currency, category = dto.category,
                            quantity = dto.quantity, logoUri = dto.logoUri, imagesUris = dto.imagesUris,
                            reelsUri = "", merchantId = dto.merchantId, merchantName = dto.merchantName,
                            merchantPhone = dto.merchantPhone, likes = dto.likes, rating = dto.rating,
                            dateAdded = if (dto.dateAdded != 0L) dto.dateAdded else System.currentTimeMillis(),
                            latitude = dto.latitude, longitude = dto.longitude, address = dto.address,
                            commercialZone = dto.commercialZone, facebookLink = dto.facebookLink,
                            instagramLink = dto.instagramLink, whatsappNumber = dto.whatsappNumber,
                            barcodeValue = dto.barcodeValue, barcodeImageUri = dto.barcodeImageUri,
                            barcodeType = dto.barcodeType
                        ).resolved()
                    )
                }
            }
        } catch (_: Exception) {  }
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

        val deletedOnServer = try {
            aiApiService.deleteReelOnServer(reelId).isSuccessful
        } catch (_: Exception) { false }
        if (!deletedOnServer) return
        shopDao.softDeleteReel(reelId)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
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
                    id = "${myId}_${targetId}",
                    followerId = myId,
                    followingId = targetId
                )
            )
        } else {
            shopDao.removeFollower(myId, targetId)
        }

        scope.launch(Dispatchers.IO) {
            try {
                if (follow) {
                    aiApiService.followUser(
                        com.example.data.ai.dto.FollowRequestDto(
                            followingId = targetId,
                            userId = myId
                        )
                    )
                } else {
                    aiApiService.unfollowUser(targetId)
                }
            } catch (_: Exception) {}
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
        try {
            val response = aiApiService.getConversations()
            if (response.isSuccessful) {
                val server = response.body().orEmpty()
                val mapped = mutableListOf<com.example.data.ai.dto.MessageConversationDto>()
                for (c in server) {
                    shopDao.insertConversation(
                        com.example.data.database.ConversationEntity(
                            id = c.id,
                            user1Id = myId,
                            user2Id = c.otherUserId,
                            otherUserName = c.name.ifBlank { "محادثة" },
                            otherUserAvatar = c.otherUserAvatar,
                            lastMessage = c.lastMessage,
                            lastMessageAt = c.time.toLongOrNull() ?: 0L,
                            unreadCount = c.unreadCount,
                            isOnline = c.otherUserOnline
                        )
                    )
                    mapped.add(c.toMessageConversationDto())
                }

                if (server.isEmpty()) {
                    val cached = shopDao.getConversations(myId).first()
                    if (cached.isNotEmpty()) {
                        return com.example.core.domain.Result.Success(cached.map { c ->
                            com.example.data.ai.dto.MessageConversationDto(
                                id = c.id, name = c.otherUserName.ifBlank { "محادثة" }, avatarInitial = c.otherUserName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "؟",
                                avatarColor = "#7C3AED", lastMessage = c.lastMessage,
                                time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(c.lastMessageAt)),
                                unreadCount = c.unreadCount, isOnline = c.isOnline,
                                otherUserId = if (c.user1Id == myId) c.user2Id else c.user1Id, otherUserAvatar = c.otherUserAvatar
                            )
                        })
                    }
                }
                return com.example.core.domain.Result.Success(mapped)
            }
        } catch (_: Exception) {

        }
        val convs = shopDao.getConversations(myId).first()
        return com.example.core.domain.Result.Success(convs.map { c ->
            com.example.data.ai.dto.MessageConversationDto(
                id = c.id, name = c.otherUserName.ifBlank { "محادثة" }, avatarInitial = c.otherUserName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "؟",
                avatarColor = "#7C3AED", lastMessage = c.lastMessage,
                time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(c.lastMessageAt)),
                unreadCount = c.unreadCount, isOnline = c.isOnline,
                otherUserId = if (c.user1Id == myId) c.user2Id else c.user1Id, otherUserAvatar = c.otherUserAvatar
            )
        })
    }

    private fun com.example.data.ai.dto.ConversationResponseDto.toMessageConversationDto() =
        com.example.data.ai.dto.MessageConversationDto(
            id = id, name = name.ifBlank { "محادثة" },
            avatarInitial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "؟",
            avatarColor = "#7C3AED", lastMessage = lastMessage, time = time,
            unreadCount = unreadCount, isOnline = otherUserOnline, otherUserId = otherUserId,
            otherUserAvatar = otherUserAvatar
        )

    suspend fun sendMessage(conversationId: String, message: String, idempotencyKey: String? = null): Boolean {
        if (currentUser.value?.id.isNullOrBlank() || conversationId.isBlank() || message.isBlank()) return false
        val idem = if (!idempotencyKey.isNullOrBlank()) idempotencyKey else java.util.UUID.randomUUID().toString()
        return try {
            val response = aiApiService.sendConversationMessage(
                conversationId,
                com.example.data.ai.dto.SendMessageRequestDto(
                    idempotencyKey = idem,
                    text = message.trim(),
                    messageType = "text"
                )
            )
            response.isSuccessful
        } catch (_: Exception) {
            false
        }
    }

    suspend fun sendProductMessage(conversationId: String, product: com.example.domain.repository.ProductShare): Boolean {
        if (currentUser.value?.id.isNullOrBlank() || conversationId.isBlank() || product.productId.isBlank()) return false
        val idem = java.util.UUID.randomUUID().toString()
        return try {
            val response = aiApiService.sendConversationMessage(
                conversationId,
                com.example.data.ai.dto.SendMessageRequestDto(
                    idempotencyKey = idem,
                    text = "📦 ${product.title}",
                    messageType = "product",
                    mediaUrl = product.imageUri,
                    product = com.example.data.ai.dto.ApiProductShareDto(
                        product.productId, product.title, product.price, product.currency, product.imageUri
                    )
                )
            )
            response.isSuccessful
        } catch (_: Exception) {
            false
        }
    }

    suspend fun sendVoiceMessage(conversationId: String, mediaUrl: String, durationSeconds: Int): Boolean {
        if (currentUser.value?.id.isNullOrBlank() || conversationId.isBlank() || mediaUrl.isBlank()) return false
        return try {
            val response = aiApiService.sendConversationMessage(
                conversationId,
                com.example.data.ai.dto.SendMessageRequestDto(
                    idempotencyKey = java.util.UUID.randomUUID().toString(),
                    text = "🎤 رسالة صوتية",
                    messageType = "voice",
                    mediaUrl = mediaUrl,
                    durationSeconds = durationSeconds.coerceIn(0, 86400),
                    mimeType = "audio/mp4"
                )
            )
            response.isSuccessful
        } catch (_: Exception) {
            false
        }
    }

    suspend fun sendFileMessage(
        conversationId: String,
        mediaUrl: String,
        fileName: String,
        fileSize: Long,
        mimeType: String
    ): Boolean {
        if (currentUser.value?.id.isNullOrBlank() || conversationId.isBlank() || mediaUrl.isBlank()) return false
        return try {
            val response = aiApiService.sendConversationMessage(
                conversationId,
                com.example.data.ai.dto.SendMessageRequestDto(
                    idempotencyKey = java.util.UUID.randomUUID().toString(),
                    text = "📎 $fileName",
                    messageType = "file",
                    mediaUrl = mediaUrl,
                    fileName = fileName.take(255),
                    fileSize = fileSize.coerceIn(0L, 16L * 1024L * 1024L),
                    mimeType = mimeType.take(128)
                )
            )
            response.isSuccessful
        } catch (_: Exception) {
            false
        }
    }

    suspend fun markConversationAsRead(conversationId: String) {
        val myId = currentUser.value?.id ?: return

        shopDao.markMessagesAsRead(conversationId, myId)
        shopDao.resetConversationUnread(conversationId)
        try { aiApiService.markConversationRead(conversationId) } catch (_: Exception) {}
        try { chatWsClient?.sendMarkRead(conversationId) } catch (_: Throwable) {}
    }

    fun getConversation(conversationId: String): kotlinx.coroutines.flow.Flow<com.example.data.ai.dto.MessageConversationDto?> {

        return shopDao.getConversationById(conversationId).map { entity ->
            entity?.let {
                val otherId = if (it.user1Id == _currentUser.value?.id) it.user2Id else it.user1Id
                val initial = it.otherUserName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "؟"
                com.example.data.ai.dto.MessageConversationDto(
                    id = it.id,
                    name = it.otherUserName.ifBlank { "محادثة" },
                    avatarInitial = initial,
                    avatarColor = "#546E7A",
                    lastMessage = it.lastMessage,
                    time = it.lastMessageAt.toString(),
                    unreadCount = it.unreadCount,
                    isOnline = it.isOnline,
                    otherUserId = otherId,
                    otherUserAvatar = it.otherUserAvatar
                )
            }
        }
    }

    suspend fun getOrCreateConversation(
        userId: String,
        otherUserName: String = "",
        otherUserAvatar: String = ""
    ): String? = withContext(Dispatchers.IO) {
        val myId = _currentUser.value?.id ?: return@withContext null

        try {
            val response = aiApiService.getOrCreateConversation(userId)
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

        val existing = shopDao.findConversationBetween(myId, userId)
        if (existing != null) return@withContext existing.id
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

        val serverTs = message.createdAt.toLongOrNull()
            ?: message.createdAt.toDoubleOrNull()?.toLong()
            ?: System.currentTimeMillis()
        val msgEntity = com.example.data.database.MessageEntity(
            id = message.id.ifBlank { java.util.UUID.randomUUID().toString() },
            conversationId = conversationId,
            senderId = message.senderId,
            messageText = message.text,
            messageType = message.messageType,
            mediaUrl = message.mediaUrl,
            isRead = message.isRead || message.senderId == myId,
            timestamp = serverTs,
            durationSeconds = message.durationSeconds,
            fileName = message.fileName,
            fileSize = message.fileSize,
            mimeType = message.mimeType,
            thumbnailUrl = message.thumbnailUrl,
            conversationSeq = message.conversationSeq,
            productJson = if (message.product != null) {
                org.json.JSONObject().apply {
                    put("id", message.product.id)
                    put("title", message.product.title)
                    put("price", message.product.price)
                    put("currency", message.product.currency)
                    put("image", message.product.image)
                }.toString()
            } else ""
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

    suspend fun uploadMedia(
        fileUri: String,
        mimeType: String,
        privateMedia: Boolean = false,
        onProgress: ((Float) -> Unit)? = null
    ): String? = withContext(Dispatchers.IO) {
        var tempPath: String? = null
        try {
            var localPath = fileUri
            if (fileUri.startsWith("content://")) {
                localPath = MediaStorage.copyUriToPersistent(context, Uri.parse(fileUri), "upload_tmp")
                if (localPath != fileUri && java.io.File(localPath).exists()) tempPath = localPath
            }
            if (localPath.startsWith("file://")) {
                localPath = Uri.parse(localPath).path ?: localPath
            }
            val file = java.io.File(localPath)
            if (!file.exists() || !file.isFile) return@withContext null

            val baseBody = file.asRequestBody(mimeType.toMediaTypeOrNull())
            val requestFile: okhttp3.RequestBody =
                if (onProgress != null) CountingRequestBody(baseBody, onProgress) else baseBody
            val body = okhttp3.MultipartBody.Part.createFormData("file", file.name, requestFile)

            val response = aiApiService.uploadMedia(if (privateMedia) "private" else "product", body)
            if (response.isSuccessful) response.body()?.cdn_url else null
        } catch (_: Exception) {
            null
        } finally {
            tempPath?.let { runCatching { java.io.File(it).delete() } }
        }
    }

    private fun isRemoteUri(uri: String): Boolean =
        uri.startsWith("http://") || uri.startsWith("https://")

    suspend fun uploadToCdn(localUri: String, onProgress: ((Float) -> Unit)? = null): String {
        if (localUri.isBlank() || isRemoteUri(localUri)) return localUri
        val mime = when {
            localUri.endsWith(".mp4") || localUri.endsWith(".webm") -> "video/mp4"
            localUri.endsWith(".png") -> "image/png"
            localUri.endsWith(".webp") -> "image/webp"
            localUri.endsWith(".mp3") || localUri.endsWith(".aac") || localUri.endsWith(".m4a") -> "audio/mpeg"
            else -> "image/jpeg"
        }
        return uploadMedia(localUri, mime, privateMedia = false, onProgress = onProgress) ?: localUri
    }

    suspend fun createReelOnServer(
        reelId: String,
        productId: String,
        videoUrl: String,
        description: String,
        thumbnailUrl: String = videoUrl,
        audioUrl: String = ""
    ): Boolean = withContext(Dispatchers.IO) {
        if (reelId.isBlank() || videoUrl.isBlank()) return@withContext false
        return@withContext try {
            val user = currentUser.value
            val resp = aiApiService.createReelOnServer(
                com.example.data.ai.dto.CreateReelRequest(
                    id = reelId,
                    productId = productId,
                    videoUri = videoUrl,
                    description = description,
                    merchantId = user?.id ?: "",
                    merchantName = user?.name ?: ""
                )
            )
            resp.isSuccessful
        } catch (_: Exception) {
            false
        }
    }

    suspend fun syncMessagesFromServer(conversationId: String, limit: Int = 100) = withContext(Dispatchers.IO) {
        try {
            val response = aiApiService.getConversationMessages(conversationId, limit = limit.coerceIn(1, 100), offset = 0)
            if (!response.isSuccessful) return@withContext false
            response.body()?.messages.orEmpty().forEach { message ->
                val product = message.product
                shopDao.insertMessage(
                    com.example.data.database.MessageEntity(
                        id = message.id,
                        conversationId = conversationId,
                        senderId = message.senderId,
                        messageText = message.text,
                        messageType = message.messageType,
                        mediaUrl = message.mediaUrl,
                        isRead = message.isRead || message.senderId == currentUser.value?.id,
                        timestamp = message.createdAt.toLongOrNull() ?: System.currentTimeMillis(),
                        status = "SENT",
                        conversationSeq = message.conversationSeq,
                        durationSeconds = message.durationSeconds,
                        fileName = message.fileName,
                        fileSize = message.fileSize,
                        mimeType = message.mimeType,
                        thumbnailUrl = message.thumbnailUrl,
                        productJson = product?.let { p ->
                            org.json.JSONObject().apply {
                                put("id", p.id); put("title", p.title); put("price", p.price)
                                put("currency", p.currency); put("image", p.image)
                            }.toString()
                        } ?: ""
                    )
                )
            }
            true
        } catch (_: Exception) { false }
    }

    fun getMessages(conversationId: String) = shopDao.getMessages(conversationId)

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

    suspend fun syncProductsFromServer(maxPages: Int = 20 ): Boolean = withContext(Dispatchers.IO) {
        try {

            val localIds = shopDao.getProductsSync(limit = 1000, offset = 0).map { it.id }.toSet().toMutableSet()

            var cursor: String? = null
            var pageCount = 0
            var hasMore = true
            while (hasMore && pageCount++ < maxPages) {
                val response = try {
                    aiApiService.getProducts(page = null, limit = 50, cursor = cursor)
                } catch (e: java.io.IOException) {
                    return@withContext false
                }
                if (!response.isSuccessful) {
                    // 4xx means a real client/auth error — do NOT report success.
                    // 404 alone is treated as empty (no products) rather than a hard failure.
                    if (response.code() == 404) break
                    return@withContext false
                }
                val serverProducts = response.body() ?: break
                if (serverProducts.isEmpty()) break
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
                                imagesUris = dto.imagesUris,
                                reelsUri = "",
                                merchantId = dto.merchantId,
                                merchantName = dto.merchantName,
                                merchantPhone = "",
                                likes = dto.likes,
                                rating = dto.rating,
                                dateAdded = if (dto.dateAdded != 0L) dto.dateAdded else System.currentTimeMillis(),
                                latitude = dto.latitude,
                                longitude = dto.longitude,
                                address = dto.address,
                                commercialZone = dto.commercialZone,
                                facebookLink = dto.facebookLink,
                                instagramLink = dto.instagramLink,
                                whatsappNumber = dto.whatsappNumber,
                                barcodeValue = dto.barcodeValue,
                                barcodeImageUri = dto.barcodeImageUri,
                                barcodeType = dto.barcodeType
                            ).resolved()
                        )
                        localIds.add(dto.id)
                    } else {

                        val existing = shopDao.getProductById(dto.id)
                        if (existing != null) {
                            shopDao.insertProduct(existing.copy(
                                title = dto.title, description = dto.description, price = dto.price,
                                category = dto.category, quantity = dto.quantity, logoUri = dto.logoUri,
                                imagesUris = dto.imagesUris, likes = dto.likes, rating = dto.rating,
                                latitude = dto.latitude, longitude = dto.longitude, address = dto.address,
                                commercialZone = dto.commercialZone, facebookLink = dto.facebookLink,
                                instagramLink = dto.instagramLink, whatsappNumber = dto.whatsappNumber,
                                barcodeValue = dto.barcodeValue, barcodeImageUri = dto.barcodeImageUri,
                                barcodeType = dto.barcodeType
                            ).resolved())
                        }
                    }
                }

                val (nextCursor, more) = parseCursorHeaders(response.headers())
                cursor = nextCursor
                hasMore = more && cursor != null && serverProducts.isNotEmpty()
                storeCursor("products", cursor)
                if (!hasMore) break
                kotlinx.coroutines.delay(50)
            }
            true
        } catch (e: java.io.IOException) { false }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
    }

    suspend fun syncReelsFromServer(maxPages: Int = 20 ): Boolean = withContext(Dispatchers.IO) {
        try {

            val localIds = shopDao.getAllReelsSync(limit = 1000).map { it.id }.toSet().toMutableSet()

            var cursor: String? = null
            var pageCount = 0
            var hasMore = true
            while (hasMore && pageCount++ < maxPages) {
                val response = try {
                    aiApiService.getReels(page = null, limit = 100, cursor = cursor)
                } catch (e: java.io.IOException) {
                    return@withContext false
                }
                if (!response.isSuccessful) {
                    return@withContext response.code() in 400..499
                }
                val serverReels = response.body() ?: break
                if (serverReels.isEmpty()) break
                for (dto in serverReels) {
                    if (dto.id !in localIds) {
                        shopDao.insertReel(
                            com.example.data.database.ReelEntity(
                                id = dto.id,
                                productId = dto.productId,
                                videoUri = dto.videoUri,
                                thumbnailUri = dto.thumbnailUri,
                                audioUri = dto.audioUri,
                                description = dto.description,
                                viewsCount = dto.viewsCount,
                                likesCount = dto.likesCount,
                                merchantId = dto.merchantId,
                                merchantName = dto.merchantName,
                                merchantAvatar = dto.merchantAvatar,
                                isVisible = dto.isVisible,
                                dateAdded = if (dto.dateAdded != 0L) dto.dateAdded else System.currentTimeMillis()
                            ).resolved()
                        )
                        localIds.add(dto.id)
                    } else {
                        val ex = shopDao.getReelById(dto.id)
                        if (ex != null) shopDao.insertReel(ex.copy(
                            videoUri = dto.videoUri, thumbnailUri = dto.thumbnailUri, audioUri = dto.audioUri,
                            description = dto.description, viewsCount = dto.viewsCount, likesCount = dto.likesCount,
                            isVisible = dto.isVisible
                        ).resolved())
                    }
                }

                val (nextCursor, more) = parseCursorHeaders(response.headers())
                cursor = nextCursor
                hasMore = more && cursor != null && serverReels.isNotEmpty()
                storeCursor("reels", cursor)
                if (!hasMore) break
                kotlinx.coroutines.delay(50)
            }
            true
        } catch (e: java.io.IOException) { false }
        catch (_: Exception) { true }
    }

    suspend fun syncMerchantsFromServer(maxPages: Int = 20 ): Boolean = withContext(Dispatchers.IO) {
        try {
            var page = 1
            while (page <= maxPages.coerceIn(1, 100)) {
                val response = try {
                    aiApiService.getMerchants(page = page, limit = 50)
                } catch (e: java.io.IOException) {
                    return@withContext false
                }
                if (!response.isSuccessful) {
                    return@withContext response.code() in 400..499
                }
                val body = response.body() ?: break
                val users = body.users
                if (users.isEmpty()) break
                for (dto in users) {
                    if (dto.id.isBlank()) continue
                    try {
                        val existing = shopDao.getMerchantById(dto.id)
                        if (existing != null) {
                            shopDao.insertMerchant(existing.copy(
                                name = dto.name.takeIf { it.isNotBlank() } ?: existing.name,
                                phone = dto.phone.takeIf { it.isNotBlank() } ?: existing.phone,
                                email = dto.email.takeIf { it.isNotBlank() } ?: existing.email,
                                avatarUri = dto.avatarUri.takeIf { it.isNotBlank() } ?: existing.avatarUri,
                                coverUri = dto.coverUri.takeIf { it.isNotBlank() } ?: existing.coverUri,
                                followersCount = dto.followersCount,
                                productsCount = dto.productsCount,
                                reelsCount = dto.reelsCount,
                                isVerified = dto.isVerified,
                                hasSubscription = dto.hasSubscription
                            ).resolved())
                        } else {
                            shopDao.insertMerchant(
                                MerchantEntity(
                                    id = dto.id,
                                    name = dto.name,
                                    phone = dto.phone,
                                    email = dto.email,
                                    avatarUri = dto.avatarUri,
                                    coverUri = dto.coverUri,
                                    followersCount = dto.followersCount,
                                    productsCount = dto.productsCount,
                                    reelsCount = dto.reelsCount,
                                    isVerified = dto.isVerified,
                                    hasSubscription = dto.hasSubscription
                                ).resolved()
                            )
                        }
                    } catch (_: Exception) { }
                }
                if (users.size < 50) break
                page++
                kotlinx.coroutines.delay(50)
            }
            true
        } catch (e: java.io.IOException) { false }
        catch (_: Exception) { true }
    }

    suspend fun flushOfflineQueue(): Boolean = withContext(Dispatchers.IO) {
        var ok = true
        try {

            val pendingProducts = shopDao.getProductsSync(limit = 1000, offset = 0)
                .filter { it.id.startsWith("local_") }
            for (p in pendingProducts) {
                try {
                    val remoteLogo = uploadToCdn(p.logoUri)
                    val remoteImages = if (p.imagesUris.isNotBlank()) {
                        p.imagesUris.split(",").filter { it.isNotBlank() }
                            .map { uploadToCdn(it) }
                            .joinToString(",")
                    } else ""
                    val remoteBarcode = if (p.barcodeImageUri.isNotBlank()) uploadToCdn(p.barcodeImageUri) else ""
                    val serverId = java.util.UUID.randomUUID().toString()
                    val resp = aiApiService.createProductOnServer(
                        com.example.data.ai.dto.CreateProductRequest(
                            id = serverId,
                            title = p.title, description = p.description, price = p.price,
                            currency = p.currency, category = p.category, quantity = p.quantity,
                            logoUri = remoteLogo, imagesUris = remoteImages,
                            merchantId = p.merchantId, merchantName = p.merchantName,
                            latitude = p.latitude, longitude = p.longitude,
                            address = p.address, commercialZone = p.commercialZone,
                            facebookLink = p.facebookLink, instagramLink = p.instagramLink,
                            whatsappNumber = p.whatsappNumber, barcodeValue = p.barcodeValue,
                            barcodeImageUri = remoteBarcode, barcodeType = p.barcodeType
                        )
                    )
                    if (!resp.isSuccessful) { ok = false; continue }
                    val localId = p.id
                    shopDao.deleteProductById(localId)
                    shopDao.insertProduct(
                        p.copy(id = serverId, logoUri = remoteLogo, imagesUris = remoteImages, barcodeImageUri = remoteBarcode)
                    )

                    val orphanedReels = shopDao.getAllReelsSync()
                        .filter { it.productId == localId }
                    for (reel in orphanedReels) {
                        try { shopDao.insertReel(reel.copy(productId = serverId)) } catch (_: Exception) { }
                    }
                } catch (_: Exception) { ok = false }
            }
        } catch (_: Exception) { ok = false }
        try {

            val pendingReels = shopDao.getAllReelsSync(limit = 50)
                .filter { !isRemoteUri(it.videoUri) }
                .take(20)
            for (r in pendingReels) {
                try {
                    val videoUrl = uploadToCdn(r.videoUri)
                    if (videoUrl.isBlank() || !isRemoteUri(videoUrl)) { ok = false; continue }
                    val thumbUrl = if (r.thumbnailUri.isNotBlank() && r.thumbnailUri != r.videoUri) {
                        uploadToCdn(r.thumbnailUri).ifBlank { videoUrl }
                    } else videoUrl
                    val created = createReelOnServer(
                        reelId = r.id, productId = r.productId, videoUrl = videoUrl,
                        description = r.description, thumbnailUrl = thumbUrl, audioUrl = r.audioUri
                    )
                    if (!created) { ok = false; continue }
                    try { shopDao.insertReel(r.copy(videoUri = videoUrl, thumbnailUri = thumbUrl)) } catch (_: Exception) { }
                } catch (_: Exception) { ok = false }
            }
        } catch (_: Exception) { ok = false }
        ok
    }

}
