package com.example.core.di
import com.example.data.ai.remote.AiApiService
import com.example.data.repository.ShopRepository
import com.example.domain.repository.NotificationRepositoryInterface
import com.example.core.domain.Result
import com.example.core.domain.AppError
import com.example.core.domain.AppErrorMapper
import com.example.data.ai.dto.NotificationDto
import kotlinx.coroutines.CancellationException
import retrofit2.Response
// F-47/F-49 (§G deletions): Reel/Message/Merchant/Auth/PayPal pass-through
// impls were deleted with their interfaces (0 remaining callers after VM
// rewiring by shard I). NotificationRepositoryImpl survives because it
// carries real HTTP-code → AppError mapping (F-44: single helper, used by
// every method; F-39: CancellationException always rethrown).
class NotificationRepositoryImpl(
    private val shopRepository: ShopRepository,
    private val aiApiService: AiApiService
) : NotificationRepositoryInterface {
    // F-44: one mapping path for every call — success body, 401 →
    // Unauthorized, other codes via AppErrorMapper (raw HTTP reason phrase
    // deliberately dropped; UI keys off the code via AppErrorStrings).
    private fun <T> mapResponse(response: Response<T>, body: (T?) -> Result<T>): Result<T> {
        return if (response.isSuccessful) {
            body(response.body())
        } else {
            Result.Error(AppErrorMapper.fromHttpCode(response.code()))
        }
    }
    override suspend fun getNotifications(): Result<List<NotificationDto>> {
        return try {
            val user = shopRepository.currentUser.value
                ?: return Result.Error(AppError.Auth.Unauthorized)
            val response = aiApiService.getNotificationsList()
            mapResponse(response) { Result.Success(it?.notifications ?: emptyList()) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: java.io.IOException) {
            Result.Error(AppError.Network.NoConnection)
        } catch (e: Exception) { Result.Error(AppErrorMapper.fromThrowable(e)) }
    }
    override suspend fun markAsRead(id: String): Result<Unit> {
        return try {
            mapResponse(aiApiService.markNotificationRead(id)) { Result.Success(Unit) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: java.io.IOException) {
            Result.Error(AppError.Network.NoConnection)
        } catch (e: Exception) { Result.Error(AppErrorMapper.fromThrowable(e)) }
    }
    override suspend fun markAllAsRead(): Result<Unit> {
        return try {
            mapResponse(aiApiService.markAllNotificationsRead()) { Result.Success(Unit) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: java.io.IOException) {
            Result.Error(AppError.Network.NoConnection)
        } catch (e: Exception) { Result.Error(AppErrorMapper.fromThrowable(e)) }
    }
    override suspend fun deleteNotification(id: String): Result<Unit> {
        return try {
            mapResponse(aiApiService.deleteNotification(id)) { Result.Success(Unit) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: java.io.IOException) {
            Result.Error(AppError.Network.NoConnection)
        } catch (e: Exception) { Result.Error(AppErrorMapper.fromThrowable(e)) }
    }
}
