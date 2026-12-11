package com.example.core.di
import com.example.data.ai.remote.AiApiService
import com.example.data.repository.ShopRepository
import com.example.domain.repository.NotificationRepositoryInterface
import com.example.core.domain.Result
import com.example.core.domain.AppError
import com.example.core.domain.AppErrorMapper
import com.example.data.ai.dto.NotificationDto
import kotlinx.coroutines.CancellationException
// F-47/F-49 (§G deletions): Reel/Message/Merchant/Auth/PayPal pass-through
// impls were deleted with their interfaces (0 remaining callers after VM
// rewiring by shard I). NotificationRepositoryImpl survives because it
// carries real HTTP-code → AppError mapping (F-44: single helper, used by
// every method; F-39: CancellationException always rethrown).
class NotificationRepositoryImpl(
    private val shopRepository: ShopRepository,
    private val aiApiService: AiApiService
) : NotificationRepositoryInterface {
    // F-44: every call maps HTTP codes via AppErrorMapper (raw HTTP reason
    // phrase deliberately dropped; UI keys off the code via AppErrorStrings).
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
