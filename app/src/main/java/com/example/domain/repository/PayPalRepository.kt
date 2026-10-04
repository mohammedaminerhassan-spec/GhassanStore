package com.example.domain.repository

import com.example.core.domain.Result
import com.example.data.ai.dto.PayPalCreateOrderResponse
import com.example.data.ai.dto.PayPalCaptureResponse
import com.example.data.ai.dto.SubscriptionPlansResponse
import com.example.data.ai.dto.SubscriptionStatusResponse

interface PayPalRepository {
    suspend fun createOrder(planId: String): Result<PayPalCreateOrderResponse>
    suspend fun captureOrder(orderId: String): Result<PayPalCaptureResponse>
    suspend fun getSubscriptionStatus(): Result<SubscriptionStatusResponse>
    suspend fun cancelSubscription(): Result<SubscriptionStatusResponse>
    suspend fun getPlans(): Result<SubscriptionPlansResponse>
}
