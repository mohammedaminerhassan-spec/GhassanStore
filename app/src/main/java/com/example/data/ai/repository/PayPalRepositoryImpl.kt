package com.example.data.ai.repository
import com.example.core.domain.AppError
import com.example.core.domain.AppErrorMapper
import com.example.core.domain.Result
import com.example.data.ai.dto.PayPalCaptureResponse
import com.example.data.ai.dto.PayPalCreateOrderResponse
import com.example.data.ai.dto.SubscriptionPlansResponse
import com.example.data.ai.dto.SubscriptionStatusResponse
import com.example.data.ai.remote.PayPalApiService
import javax.inject.Inject
import javax.inject.Singleton
@Singleton
class PayPalRepositoryImpl @Inject constructor(
    private val apiService: PayPalApiService
) {
    suspend fun createOrder(planId: String): Result<PayPalCreateOrderResponse> {
        return try {
            val response = apiService.createOrder(
                com.example.data.ai.dto.PayPalCreateOrderRequest(planId)
            )
            if (response.isSuccessful) {
                val body = response.body()
                // Validate the deep-link payload before ShopPayPalController
                // persists it as pending: a blank approval_url would open
                // an empty browser intent, and a blank order_id would make
                // the deep-link guard compare against "" forever.
                when {
                    body == null -> Result.Error(AppError.Unknown())
                    body.approvalUrl.isBlank() -> Result.Error(AppError.Unknown())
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
                com.example.data.ai.dto.PayPalCaptureRequest(orderId)
            )
            if (response.isSuccessful) {
                val body = response.body()
                // A 200 does not mean the payment completed: the backend
                // answers success=false when PayPal did not report COMPLETED.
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
