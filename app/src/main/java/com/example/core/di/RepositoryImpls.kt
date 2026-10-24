package com.example.core.di
import com.example.data.ai.remote.AuthApiService
import com.example.data.ai.remote.AiApiService
import com.example.data.ai.remote.PasswordResetRequestDto
import com.example.data.ai.remote.TokenStore
import com.example.data.ai.remote.ResetPasswordRequestDto
import com.example.data.ai.remote.VerifyResetCodeRequestDto
import com.example.data.repository.ShopRepository
import com.example.domain.repository.ReelRepositoryInterface
import com.example.domain.repository.MessageRepositoryInterface
import com.example.domain.repository.MerchantRepositoryInterface
import com.example.domain.repository.AuthRepositoryInterface
import com.example.domain.repository.NotificationRepositoryInterface
import com.example.core.domain.Result
import com.example.data.ai.dto.NotificationDto
import com.example.data.database.MerchantEntity
import com.example.data.repository.LoginResult
import com.example.data.repository.SignupResult
import kotlinx.coroutines.flow.Flow
class ReelRepositoryImpl(
    private val shopRepository: ShopRepository,
    private val engagementRepository: com.example.data.repository.EngagementRepository
) : ReelRepositoryInterface {
    override fun getAllReels() = shopRepository.getAllReels()
    override fun getRecentVisibleReels(limit: Int) = shopRepository.getRecentVisibleReels(limit)
    override fun getReelsByMerchant(merchantId: String) = shopRepository.getReelsByMerchant(merchantId)
    override fun getRecentReelsByMerchant(merchantId: String, limit: Int) = shopRepository.getRecentReelsByMerchant(merchantId, limit)
    override fun getRecentOwnerReelsByMerchant(merchantId: String, limit: Int) = shopRepository.getRecentOwnerReelsByMerchant(merchantId, limit)
    override suspend fun addReel(productId: String, videoUri: String, description: String): Result<Unit> {
        return try {
            shopRepository.addReelDirectly(productId, videoUri, description)
            Result.Success(Unit)
        } catch (e: Exception) {
            Result.Error(com.example.core.domain.AppError.Unknown(e))
        }
    }
    override suspend fun addReelDirectly(productId: String, videoUri: String, description: String): Result<Unit> {
        return try {
            shopRepository.addReelDirectly(productId, videoUri, description)
            Result.Success(Unit)
        } catch (e: Exception) {
            Result.Error(com.example.core.domain.AppError.Unknown(e))
        }
    }
    override suspend fun toggleLike(reelId: String, productId: String?) {
        val nowLiked = engagementRepository.toggleLikedReel(reelId)
        shopRepository.toggleReelLike(reelId, productId, nowLiked)
    }
    override fun isLiked(reelId: String): Boolean = reelId in engagementRepository.likedReelIds.value
    override fun getLikedReelIds() = engagementRepository.likedReelIds
    override fun getReelReactions() = engagementRepository.reelReactions
    override suspend fun setReaction(reelId: String, reaction: String?) {
        engagementRepository.setReaction(reelId, reaction)
    }
    override fun getReaction(reelId: String): String? = engagementRepository.reelReactions.value[reelId]
    override suspend fun softDeleteReel(reelId: String) {
        shopRepository.softDeleteReel(reelId)
    }
    override suspend fun updateReelDescription(reelId: String, newDescription: String): Boolean =
        shopRepository.updateReelDescription(reelId, newDescription)
    override suspend fun retryReelUpload(reelId: String) {
        shopRepository.retryReelUpload(reelId)
    }
}
class MessageRepositoryImpl(
    private val shopRepository: ShopRepository
) : MessageRepositoryInterface {
    override suspend fun getConversations() = shopRepository.getConversations()
    override suspend fun sendMessage(conversationId: String, message: String, idempotencyKey: String?): Result<Unit> =
        if (shopRepository.sendMessage(conversationId, message, idempotencyKey)) Result.Success(Unit)
        else Result.Error(com.example.core.domain.AppError.Unknown(Exception("Message send failed")))
    override suspend fun sendProductMessage(conversationId: String, product: com.example.domain.repository.ProductShare, idempotencyKey: String?): Result<Unit> =
        if (shopRepository.sendProductMessage(conversationId, product, idempotencyKey)) Result.Success(Unit)
        else Result.Error(com.example.core.domain.AppError.Unknown(Exception("Product message send failed")))
    override suspend fun sendVoiceMessage(conversationId: String, mediaUrl: String, durationSeconds: Int, idempotencyKey: String?): Result<Unit> =
        if (shopRepository.sendVoiceMessage(conversationId, mediaUrl, durationSeconds, idempotencyKey)) Result.Success(Unit)
        else Result.Error(com.example.core.domain.AppError.Unknown(Exception("Voice message send failed")))
    override suspend fun sendLocationMessage(conversationId: String, lat: Double, lng: Double, address: String, name: String, idempotencyKey: String?): Result<Unit> =
        if (shopRepository.sendLocationMessage(conversationId, lat, lng, address, name, idempotencyKey)) Result.Success(Unit)
        else Result.Error(com.example.core.domain.AppError.Unknown(Exception("Location message send failed")))
    override suspend fun sendFileMessage(conversationId: String, mediaUrl: String, fileName: String, fileSize: Long, mimeType: String, idempotencyKey: String?): Result<Unit> =
        if (shopRepository.sendFileMessage(conversationId, mediaUrl, fileName, fileSize, mimeType, idempotencyKey)) Result.Success(Unit)
        else Result.Error(com.example.core.domain.AppError.Unknown(Exception("File message send failed")))
    override suspend fun markAsRead(conversationId: String): Result<Unit> {
        shopRepository.markConversationAsRead(conversationId)
        return Result.Success(Unit)
    }
    override suspend fun saveIncomingMessage(conversationId: String, message: com.example.data.websocket.ChatMessageDto): Result<Unit> {
        shopRepository.saveIncomingMessage(conversationId, message)
        return Result.Success(Unit)
    }
    override fun getConversation(conversationId: String) = shopRepository.getConversation(conversationId)
    override fun getMessages(conversationId: String) = shopRepository.getMessages(conversationId)
    override suspend fun syncMessagesFromServer(conversationId: String, limit: Int): Boolean =
        shopRepository.syncMessagesFromServer(conversationId, limit)
    override suspend fun loadOlderMessages(conversationId: String, limit: Int): Int =
        shopRepository.loadOlderMessages(conversationId, limit)
    override fun widenRecentWindow() {
        shopRepository.widenRecentWindow()
    }
    override suspend fun uploadMedia(fileUri: String, mimeType: String, privateMedia: Boolean): Result<String?> {
        return try {
            val url = shopRepository.uploadMedia(fileUri, mimeType, privateMedia)
            if (url.isNullOrBlank()) Result.Error(com.example.core.domain.AppError.Media.ProcessingFailed("upload_failed"))
            else Result.Success(url)
        } catch (e: Exception) {
            Result.Error(com.example.core.domain.AppError.Unknown(e))
        }
    }
}
class MerchantRepositoryImpl(
    private val shopRepository: ShopRepository,
    private val authApiService: AuthApiService
) : MerchantRepositoryInterface {
    override fun getCurrentUser(): Flow<MerchantEntity?> = shopRepository.currentUser
    override suspend fun getMerchantProfile(id: String): Result<MerchantEntity> {
        val merchant = shopRepository.getMerchantProfile(id)
        return if (merchant != null) Result.Success(merchant) else Result.Error(com.example.core.domain.AppError.Unknown(Exception("Merchant not found")))
    }
    override suspend fun updateProfile(name: String, phone: String, avatar: String, cover: String): Result<MerchantEntity> {
        val saved = shopRepository.updateProfile(name, phone, avatar, cover)
        if (!saved) {
            return Result.Error(com.example.core.domain.AppError.Unknown(Exception("Profile update failed on server")))
        }
        val updated = shopRepository.currentUser.value
        return if (updated != null) Result.Success(updated) else Result.Error(com.example.core.domain.AppError.Unknown(Exception("Updated profile was not available locally")))
    }
    override suspend fun logout() = shopRepository.logout()
    override fun isLoggedIn(): Boolean = shopRepository.currentUser.value != null
    override suspend fun checkEmailExists(email: String): Boolean = try {
        val response = authApiService.checkEmailExists(email)
        response.isSuccessful && response.body()?.exists == true
    } catch (_: Exception) { false }
    override suspend fun requestPasswordReset(email: String): Boolean =
        shopRepository.requestPasswordResetByEmail(email)
    override suspend fun verifyPasswordReset(email: String, code: String): Boolean =
        shopRepository.verifyPasswordResetCode(email, code)
}
class AuthRepositoryImpl(
    private val shopRepository: ShopRepository,
    private val authApiService: AuthApiService
) : AuthRepositoryInterface {
    override suspend fun performEmailPasswordLogin(email: String, password: String): LoginResult = shopRepository.performEmailPasswordLogin(email, password)
    override suspend fun performEmailPasswordSignup(email: String, name: String, phone: String, password: String): SignupResult = shopRepository.performEmailPasswordSignup(email, name, phone, password)
    override fun isValidEmail(email: String): Boolean = shopRepository.isValidEmail(email)
    override suspend fun checkEmailExists(email: String): Boolean = try {
        val response = authApiService.checkEmailExists(email)
        response.isSuccessful && response.body()?.exists == true
    } catch (_: Exception) { false }
    override suspend fun requestPasswordReset(email: String): Boolean {
        return try {
            shopRepository.requestPasswordResetByEmail(email)
        } catch (e: Exception) { false }
    }
    override suspend fun verifyPasswordReset(email: String, code: String): Boolean = try {
        authApiService.verifyResetCode(VerifyResetCodeRequestDto(email, code)).isSuccessful
    } catch (_: Exception) { false }
    override suspend fun updatePassword(email: String, code: String, newPassword: String): Boolean = try {
        authApiService.resetPassword(ResetPasswordRequestDto(email, code, newPassword)).isSuccessful
    } catch (_: Exception) { false }
    override fun logout() = shopRepository.logout()
}
class NotificationRepositoryImpl(
    private val shopRepository: ShopRepository,
    private val aiApiService: AiApiService
) : NotificationRepositoryInterface {
    override suspend fun getNotifications(): Result<List<NotificationDto>> {
        return try {
            if (shopRepository.currentUser.value == null) {
                return Result.Error(com.example.core.domain.AppError.Auth.Unauthorized)
            }
            val response = aiApiService.getNotificationsList()
            if (response.isSuccessful) {
                Result.Success(response.body()?.notifications ?: emptyList())
            } else if (response.code() == 401) {
                Result.Error(com.example.core.domain.AppError.Auth.Unauthorized)
            } else {
                Result.Error(com.example.core.domain.AppError.Network.ServerError(response.code(), response.message()))
            }
        } catch (e: java.io.IOException) {
            Result.Error(com.example.core.domain.AppError.Network.NoConnection)
        } catch (e: Exception) { Result.Error(com.example.core.domain.AppError.Unknown(e)) }
    }
    override suspend fun markAsRead(id: String): Result<Unit> {
        return try {
            val response = aiApiService.markNotificationRead(id)
            when {
                response.isSuccessful -> Result.Success(Unit)
                response.code() == 401 -> Result.Error(com.example.core.domain.AppError.Auth.Unauthorized)
                else -> Result.Error(com.example.core.domain.AppError.Network.ServerError(response.code(), response.message()))
            }
        } catch (e: java.io.IOException) {
            Result.Error(com.example.core.domain.AppError.Network.NoConnection)
        } catch (e: Exception) { Result.Error(com.example.core.domain.AppError.Unknown(e)) }
    }
    override suspend fun markAllAsRead(): Result<Unit> {
        return try {
            val response = aiApiService.markAllNotificationsRead()
            when {
                response.isSuccessful -> Result.Success(Unit)
                response.code() == 401 -> Result.Error(com.example.core.domain.AppError.Auth.Unauthorized)
                else -> Result.Error(com.example.core.domain.AppError.Network.ServerError(response.code(), response.message()))
            }
        } catch (e: java.io.IOException) {
            Result.Error(com.example.core.domain.AppError.Network.NoConnection)
        } catch (e: Exception) { Result.Error(com.example.core.domain.AppError.Unknown(e)) }
    }
    override suspend fun deleteNotification(id: String): Result<Unit> {
        return try {
            val response = aiApiService.deleteNotification(id)
            when {
                response.isSuccessful -> Result.Success(Unit)
                response.code() == 401 -> Result.Error(com.example.core.domain.AppError.Auth.Unauthorized)
                else -> Result.Error(com.example.core.domain.AppError.Network.ServerError(response.code(), response.message()))
            }
        } catch (e: java.io.IOException) {
            Result.Error(com.example.core.domain.AppError.Network.NoConnection)
        } catch (e: Exception) { Result.Error(com.example.core.domain.AppError.Unknown(e)) }
    }
}
