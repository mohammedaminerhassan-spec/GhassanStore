package com.ghassanstore.app.data.ai.repository
import com.ghassanstore.app.core.domain.AppError
import com.ghassanstore.app.core.domain.AppErrorMapper
import com.ghassanstore.app.core.domain.Result
import com.ghassanstore.app.data.ai.dto.PayPalCaptureResponse
import com.ghassanstore.app.data.ai.dto.PayPalCreateOrderResponse
import com.ghassanstore.app.data.ai.dto.SubscriptionPlansResponse
import com.ghassanstore.app.data.ai.dto.SubscriptionStatusResponse
import com.ghassanstore.app.data.ai.remote.PayPalApiService
import javax.inject.Inject
import javax.inject.Singleton
import androidx.core.net.toUri
@Singleton
class PayPalRepositoryImpl @Inject constructor(
    private val apiService: PayPalApiService
) {
    suspend fun createOrder(planId: String): Result<PayPalCreateOrderResponse> {
        return try {
            val response = apiService.createOrder(
                com.ghassanstore.app.data.ai.dto.PayPalCreateOrderRequest(planId)
            )
            if (response.isSuccessful) {
                val body = response.body()
                val approvalUri = body?.approvalUrl?.let { runCatching { (it).toUri() }.getOrNull() }
                val approvalHost = approvalUri?.host?.lowercase().orEmpty()
                val validApprovalUrl = approvalUri != null &&
                    approvalUri.scheme.equals("https", ignoreCase = true) &&
                    (approvalHost == "paypal.com" || approvalHost.endsWith(".paypal.com"))
                when {
                    body == null -> Result.Error(AppError.Unknown())
                    body.approvalUrl.isBlank() || !validApprovalUrl -> Result.Error(AppError.Unknown())
                    body.orderId.isBlank() -> Result.Error(AppError.Unknown())
                    else -> Result.Success(body)
                }
            } else {
                Result.Error(AppErrorMapper.fromHttpCode(response.code()))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(AppErrorMapper.fromThrowable(e))
        }
    }
    suspend fun captureOrder(orderId: String): Result<PayPalCaptureResponse> {
        return try {
            val response = apiService.captureOrder(
                com.ghassanstore.app.data.ai.dto.PayPalCaptureRequest(orderId)
            )
            if (response.isSuccessful) {
                val body = response.body()
                if (body == null) Result.Error(AppError.Unknown())
                else if (!body.success) Result.Error(AppError.Network.ServerError(402, null))
                else Result.Success(body)
            } else {
                Result.Error(AppErrorMapper.fromHttpCode(response.code()))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(AppErrorMapper.fromThrowable(e))
        }
    }
    suspend fun getSubscriptionStatus(): Result<SubscriptionStatusResponse> {
        return try {
            val response = apiService.getSubscriptionStatus()
            if (response.isSuccessful) {
                response.body()?.let { Result.Success(it) } ?: Result.Error(AppError.Unknown())
            } else {
                Result.Error(AppErrorMapper.fromHttpCode(response.code()))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(AppErrorMapper.fromThrowable(e))
        }
    }
    suspend fun cancelSubscription(): Result<SubscriptionStatusResponse> {
        return try {
            val response = apiService.cancelSubscription()
            if (response.isSuccessful) {
                response.body()?.let { Result.Success(it) } ?: Result.Error(AppError.Unknown())
            } else {
                Result.Error(AppErrorMapper.fromHttpCode(response.code()))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(AppErrorMapper.fromThrowable(e))
        }
    }
    suspend fun getPlans(): Result<SubscriptionPlansResponse> {
        return try {
            val response = apiService.getPlans()
            if (response.isSuccessful) {
                response.body()?.let { Result.Success(it) } ?: Result.Error(AppError.Unknown())
            } else {
                Result.Error(AppErrorMapper.fromHttpCode(response.code()))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(AppErrorMapper.fromThrowable(e))
        }
    }
}
