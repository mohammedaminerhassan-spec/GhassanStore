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
import retrofit2.http.Path

interface PayPalApiService {
    @POST("api/v1/payments/create-order")
    suspend fun createOrder(@Body request: PayPalCreateOrderRequest): Response<PayPalCreateOrderResponse>

    @POST("api/v1/payments/capture-order")
    suspend fun captureOrder(@Body request: PayPalCaptureRequest): Response<PayPalCaptureResponse>

    @GET("api/v1/payments/subscription/{userId}")
    suspend fun getSubscriptionStatus(@Path("userId") userId: String = ""): Response<SubscriptionStatusResponse>

    @POST("api/v1/payments/subscription/{userId}/cancel")
    suspend fun cancelSubscription(@Path("userId") userId: String = ""): Response<SubscriptionStatusResponse>

    @GET("api/v1/payments/plans")
    suspend fun getPlans(): Response<SubscriptionPlansResponse>

    @POST("api/v1/payments/webhook")
    suspend fun handleWebhook(@Body body: String): Response<Unit>
}