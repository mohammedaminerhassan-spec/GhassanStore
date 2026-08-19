package com.example.core.di

import com.example.data.ai.remote.AiApiClient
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
    private val shopRepository: ShopRepository
) : ReelRepositoryInterface {

    override fun getAllReels() = shopRepository.getAllReels()

    override fun getReelsByMerchant(merchantId: String) = shopRepository.getReelsByMerchant(merchantId)

    override suspend fun addReel(productId: String, videoUri: String, description: String): Result<Unit> {
        shopRepository.addReelDirectly(productId, videoUri, description)
        return Result.Success(Unit)
    }

    override suspend fun addReelDirectly(productId: String, videoUri: String, description: String): Result<Unit> {
        shopRepository.addReelDirectly(productId, videoUri, description)
        return Result.Success(Unit)
    }

    override suspend fun toggleLike(reelId: String, productId: String?) {
        shopRepository.toggleReelLike(reelId, productId)
    }

    override fun isLiked(reelId: String): Boolean = shopRepository.isReelLiked(reelId)

    override fun getLikedReelIds() = shopRepository.getLikedReelIds()

    override fun getReelReactions() = shopRepository.getReelReactions()

    override suspend fun setReaction(reelId: String, reaction: String?) {
        shopRepository.setReelReaction(reelId, reaction)
    }

    override fun getReaction(reelId: String): String? = shopRepository.getReelReaction(reelId)

    override suspend fun softDeleteReel(reelId: String) {
        shopRepository.softDeleteReel(reelId)
    }
}

class MessageRepositoryImpl(
    private val shopRepository: ShopRepository
) : MessageRepositoryInterface {

    override suspend fun getConversations() = shopRepository.getConversations()

    override suspend fun sendMessage(conversationId: String, message: String): Result<Unit> {
        shopRepository.sendMessage(conversationId, message)
        return Result.Success(Unit)
    }

    override suspend fun sendProductMessage(conversationId: String, product: com.example.domain.repository.ProductShare): Result<Unit> {
        shopRepository.sendProductMessage(conversationId, product)
        return Result.Success(Unit)
    }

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

    override suspend fun uploadMedia(fileUri: String, mimeType: String): Result<String?> {
        val url = shopRepository.uploadMedia(fileUri, mimeType)
        return Result.Success(url)
    }
}

class MerchantRepositoryImpl(
    private val shopRepository: ShopRepository
) : MerchantRepositoryInterface {
    override fun getCurrentUser(): Flow<MerchantEntity?> = shopRepository.currentUser
    override suspend fun getMerchantProfile(id: String): Result<MerchantEntity> {
        val merchant = shopRepository.getMerchantProfile(id)
        return if (merchant != null) Result.Success(merchant) else Result.Error(com.example.core.domain.AppError.Unknown(Exception("Merchant not found")))
    }
    override suspend fun updateProfile(name: String, phone: String, avatar: String, cover: String): Result<MerchantEntity> {
        shopRepository.updateProfile(name, phone, avatar, cover)
        val updated = shopRepository.currentUser.value
        return if (updated != null) Result.Success(updated) else Result.Error(com.example.core.domain.AppError.Unknown(Exception("Update failed")))
    }
    override suspend fun logout() = shopRepository.logout()
    override fun isLoggedIn(): Boolean = shopRepository.currentUser.value != null
    override suspend fun checkEmailExists(email: String): Boolean = try {
        val response = AiApiClient.authService.checkEmailExists(email)
        response.isSuccessful && response.body()?.exists == true
    } catch (_: Exception) { false }

    override suspend fun requestPasswordReset(email: String): Boolean =
        shopRepository.requestPasswordResetByEmail(email)

    override suspend fun verifyPasswordReset(email: String, code: String): Boolean {
        return try {
            val response = AiApiClient.authService.verifyResetCode(
                VerifyResetCodeRequestDto(email, code)
            )
            response.isSuccessful
        } catch (_: Exception) { false }
    }

    override suspend fun updatePassword(email: String, newPassword: String) {
        shopRepository.updatePassword(email, newPassword)
    }
}

class AuthRepositoryImpl(
    private val shopRepository: ShopRepository
) : AuthRepositoryInterface {
    override suspend fun performEmailPasswordLogin(email: String, password: String): LoginResult = shopRepository.performEmailPasswordLogin(email, password)
    override suspend fun performEmailPasswordSignup(email: String, name: String, phone: String, password: String): SignupResult = shopRepository.performEmailPasswordSignup(email, name, phone, password)
    override fun isValidEmail(email: String): Boolean = shopRepository.isValidEmail(email)
    override suspend fun checkEmailExists(email: String): Boolean = try {
        val response = AiApiClient.authService.checkEmailExists(email)
        response.isSuccessful && response.body()?.exists == true
    } catch (_: Exception) { false }
    override suspend fun requestPasswordReset(email: String): Boolean {
        return try {
            shopRepository.requestPasswordResetByEmail(email)
        } catch (e: Exception) { false }
    }
    override suspend fun verifyPasswordReset(email: String, code: String): Boolean = try {
        AiApiClient.authService.verifyResetCode(VerifyResetCodeRequestDto(email, code)).isSuccessful
    } catch (_: Exception) { false }

    override suspend fun updatePassword(email: String, code: String, newPassword: String): Boolean = try {
        AiApiClient.authService.resetPassword(ResetPasswordRequestDto(email, code, newPassword)).isSuccessful
    } catch (_: Exception) { false }
    override fun logout() = shopRepository.logout()
}

class NotificationRepositoryImpl(
    private val shopRepository: ShopRepository
) : NotificationRepositoryInterface {
    override suspend fun getNotifications(): Result<List<NotificationDto>> {
        return try {
            val user = shopRepository.currentUser.value ?: return Result.Success(emptyList())
            val response = AiApiClient.service.getNotifications(user.id)
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) Result.Success(body)
                else Result.Success(emptyList())
            } else {
                Result.Success(emptyList())
            }
        } catch (e: Exception) { Result.Success(emptyList()) }
    }
    override suspend fun markAsRead(id: String): Result<Unit> {
        return try {
            AiApiClient.service.markNotificationRead(id)
            Result.Success(Unit)
        } catch (e: Exception) { Result.Error(com.example.core.domain.AppError.Unknown(e)) }
    }
    override suspend fun markAllAsRead(): Result<Unit> {
        return try {
            AiApiClient.service.markAllNotificationsRead()
            Result.Success(Unit)
        } catch (e: Exception) { Result.Error(com.example.core.domain.AppError.Unknown(e)) }
    }
    override suspend fun deleteNotification(id: String): Result<Unit> {
        return try {
            AiApiClient.service.deleteNotification(id)
            Result.Success(Unit)
        } catch (e: Exception) { Result.Error(com.example.core.domain.AppError.Unknown(e)) }
    }
}