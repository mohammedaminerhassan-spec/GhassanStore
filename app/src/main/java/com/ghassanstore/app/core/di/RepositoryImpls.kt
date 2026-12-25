package com.ghassanstore.app.core.di
import com.ghassanstore.app.data.ai.remote.AiApiService
import com.ghassanstore.app.data.repository.ShopRepository
import com.ghassanstore.app.domain.repository.NotificationRepositoryInterface
import com.ghassanstore.app.core.domain.Result
import com.ghassanstore.app.core.domain.AppError
import com.ghassanstore.app.core.domain.AppErrorMapper
import com.ghassanstore.app.data.ai.dto.NotificationDto
import kotlinx.coroutines.CancellationException
class NotificationRepositoryImpl(
    private val shopRepository: ShopRepository,
    private val aiApiService: AiApiService
) : NotificationRepositoryInterface {
    override suspend fun getNotifications(): Result<List<NotificationDto>> {
        return try {
            shopRepository.currentUser.value
                ?: return Result.Error(AppError.Auth.Unauthorized)
            val response = aiApiService.getNotificationsList()
            if (!response.isSuccessful) {
                Result.Error(AppErrorMapper.fromHttpCode(response.code()))
            } else {
                Result.Success(response.body()?.notifications ?: emptyList())
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: java.io.IOException) {
            Result.Error(AppError.Network.NoConnection)
        } catch (e: Exception) { Result.Error(AppErrorMapper.fromThrowable(e)) }
    }
    override suspend fun markAsRead(id: String): Result<Unit> {
        return try {
            val response = aiApiService.markNotificationRead(id)
            if (!response.isSuccessful) {
                Result.Error(AppErrorMapper.fromHttpCode(response.code()))
            } else {
                Result.Success(Unit)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: java.io.IOException) {
            Result.Error(AppError.Network.NoConnection)
        } catch (e: Exception) { Result.Error(AppErrorMapper.fromThrowable(e)) }
    }
    override suspend fun markAllAsRead(): Result<Unit> {
        return try {
            val response = aiApiService.markAllNotificationsRead()
            if (!response.isSuccessful) {
                Result.Error(AppErrorMapper.fromHttpCode(response.code()))
            } else {
                Result.Success(Unit)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: java.io.IOException) {
            Result.Error(AppError.Network.NoConnection)
        } catch (e: Exception) { Result.Error(AppErrorMapper.fromThrowable(e)) }
    }
    override suspend fun deleteNotification(id: String): Result<Unit> {
        return try {
            val response = aiApiService.deleteNotification(id)
            if (!response.isSuccessful) {
                Result.Error(AppErrorMapper.fromHttpCode(response.code()))
            } else {
                Result.Success(Unit)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: java.io.IOException) {
            Result.Error(AppError.Network.NoConnection)
        } catch (e: Exception) { Result.Error(AppErrorMapper.fromThrowable(e)) }
    }
}
