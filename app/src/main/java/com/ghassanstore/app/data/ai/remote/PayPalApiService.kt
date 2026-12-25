package com.ghassanstore.app.data.ai.remote
import com.ghassanstore.app.data.ai.dto.PayPalCaptureRequest
import com.ghassanstore.app.data.ai.dto.PayPalCaptureResponse
import com.ghassanstore.app.data.ai.dto.PayPalCreateOrderRequest
import com.ghassanstore.app.data.ai.dto.PayPalCreateOrderResponse
import com.ghassanstore.app.data.ai.dto.SubscriptionPlansResponse
import com.ghassanstore.app.data.ai.dto.SubscriptionStatusResponse
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
interface PayPalApiService {
    @POST("api/v1/payments/create-order")
    suspend fun createOrder(@Body request: PayPalCreateOrderRequest): Response<PayPalCreateOrderResponse>
    @POST("api/v1/payments/capture-order")
    suspend fun captureOrder(@Body request: PayPalCaptureRequest): Response<PayPalCaptureResponse>
    @GET("api/v1/payments/subscription/status")
    suspend fun getSubscriptionStatus(): Response<SubscriptionStatusResponse>
    @POST("api/v1/payments/subscription/cancel")
    suspend fun cancelSubscription(): Response<SubscriptionStatusResponse>
    @GET("api/v1/payments/plans")
    suspend fun getPlans(): Response<SubscriptionPlansResponse>
}
