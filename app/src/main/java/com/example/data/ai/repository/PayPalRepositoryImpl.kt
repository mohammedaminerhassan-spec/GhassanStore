package com.example.data.ai.repository
import com.example.core.domain.AppError
import com.example.core.domain.Result
import com.example.data.ai.dto.PayPalCaptureResponse
import com.example.data.ai.dto.PayPalCreateOrderResponse
import com.example.data.ai.dto.SubscriptionPlansResponse
import com.example.data.ai.dto.SubscriptionStatusResponse
import com.example.data.ai.remote.PayPalApiService
import com.example.domain.repository.PayPalRepository
import javax.inject.Inject
import javax.inject.Singleton
@Singleton
class PayPalRepositoryImpl @Inject constructor(
    private val apiService: PayPalApiService
) : PayPalRepository {
    override suspend fun createOrder(planId: String): Result<PayPalCreateOrderResponse> {
        return try {
            val response = apiService.createOrder(
                com.example.data.ai.dto.PayPalCreateOrderRequest(planId)
            )
            if (response.isSuccessful) {
                response.body()?.let { Result.Success(it) } ?: Result.Error(AppError.NetworkError("Empty response"))
            } else {
                Result.Error(AppError.NetworkError("Failed to create order: ${response.code()}"))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(AppError.NetworkError(e.message ?: "Network error"))
        }
    }
    override suspend fun captureOrder(orderId: String): Result<PayPalCaptureResponse> {
        return try {
            val response = apiService.captureOrder(
                com.example.data.ai.dto.PayPalCaptureRequest(orderId)
            )
            if (response.isSuccessful) {
                val body = response.body()
                // A 200 does not mean the payment completed: the backend
                // answers success=false when PayPal did not report COMPLETED.
                if (body == null) Result.Error(AppError.NetworkError("Empty response"))
                else if (!body.success) Result.Error(AppError.NetworkError("Payment not completed (${body.status})"))
                else Result.Success(body)
            } else {
                Result.Error(AppError.NetworkError("Failed to capture order: ${response.code()}"))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(AppError.NetworkError(e.message ?: "Network error"))
        }
    }
    override suspend fun getSubscriptionStatus(): Result<SubscriptionStatusResponse> {
        return try {
            val response = apiService.getSubscriptionStatus()
            if (response.isSuccessful) {
                response.body()?.let { Result.Success(it) } ?: Result.Error(AppError.NetworkError("Empty response"))
            } else {
                Result.Error(AppError.NetworkError("Failed to get subscription: ${response.code()}"))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(AppError.NetworkError(e.message ?: "Network error"))
        }
    }
    override suspend fun cancelSubscription(): Result<SubscriptionStatusResponse> {
        return try {
            val response = apiService.cancelSubscription()
            if (response.isSuccessful) {
                response.body()?.let { Result.Success(it) } ?: Result.Error(AppError.NetworkError("Empty response"))
            } else {
                Result.Error(AppError.NetworkError("Failed to cancel subscription: ${response.code()}"))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(AppError.NetworkError(e.message ?: "Network error"))
        }
    }
    override suspend fun getPlans(): Result<SubscriptionPlansResponse> {
        return try {
            val response = apiService.getPlans()
            if (response.isSuccessful) {
                response.body()?.let { Result.Success(it) } ?: Result.Error(AppError.NetworkError("Empty response"))
            } else {
                Result.Error(AppError.NetworkError("Failed to get plans: ${response.code()}"))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(AppError.NetworkError(e.message ?: "Network error"))
        }
    }
}
