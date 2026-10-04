package com.example.domain.usecase

import com.example.core.domain.Result
import com.example.data.ai.dto.PayPalCaptureResponse
import com.example.data.ai.dto.PayPalCreateOrderResponse
import com.example.data.ai.dto.SubscriptionPlansResponse
import com.example.data.ai.dto.SubscriptionStatusResponse
import com.example.domain.repository.PayPalRepository
import javax.inject.Inject

class CreatePayPalOrderUseCase @Inject constructor(
    private val repository: PayPalRepository
) {
    suspend operator fun invoke(planId: String): Result<PayPalCreateOrderResponse> = repository.createOrder(planId)
}

class CapturePayPalOrderUseCase @Inject constructor(
    private val repository: PayPalRepository
) {
    suspend operator fun invoke(orderId: String): Result<PayPalCaptureResponse> = repository.captureOrder(orderId)
}

class GetSubscriptionStatusUseCase @Inject constructor(
    private val repository: PayPalRepository
) {
    suspend operator fun invoke(): Result<SubscriptionStatusResponse> = repository.getSubscriptionStatus()
}

class CancelSubscriptionUseCase @Inject constructor(
    private val repository: PayPalRepository
) {
    suspend operator fun invoke(): Result<SubscriptionStatusResponse> = repository.cancelSubscription()
}

class GetSubscriptionPlansUseCase @Inject constructor(
    private val repository: PayPalRepository
) {
    suspend operator fun invoke(): Result<SubscriptionPlansResponse> = repository.getPlans()
}
