package com.example.data.ai.remote

import com.example.data.ai.dto.PayPalCaptureRequest
import com.example.data.ai.dto.PayPalCaptureResponse
import com.example.data.ai.dto.PayPalCreateOrderRequest
import com.example.data.ai.dto.PayPalCreateOrderResponse
import com.example.data.ai.dto.SubscriptionPlansResponse
import com.example.data.ai.dto.SubscriptionStatusResponse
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

    // NOTE: POST /payments/webhook is intentionally absent here. PayPal calls
    // it server-to-server with signature headers; a client call can never
    // verify and always fails. Activation flows must poll subscription/status.
}