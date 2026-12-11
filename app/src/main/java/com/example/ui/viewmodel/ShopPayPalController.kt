package com.example.ui.viewmodel
import android.content.Intent
import android.net.Uri
import com.example.core.domain.Result
import com.example.core.security.StorageKeys
import com.example.data.ai.repository.PayPalRepositoryImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
class ShopPayPalController(
    private val scope: CoroutineScope,
    private val secureStorage: com.example.core.security.SecureStorage,
    private val payPalRepository: PayPalRepositoryImpl
) {
    private val _isPremium = MutableStateFlow(false)
    val isPremium: StateFlow<Boolean> = _isPremium.asStateFlow()
    private val _subscriptionPlan = MutableStateFlow(
        secureStorage.getString(StorageKeys.SUBSCRIPTION_PLAN, "") ?: ""
    )
    val subscriptionPlan: StateFlow<String> = _subscriptionPlan.asStateFlow()
    val subscriptionTier: StateFlow<com.example.domain.model.SubscriptionTier> = combine(_isPremium, _subscriptionPlan) { premium, plan ->
        com.example.domain.model.SubscriptionManager.getTier(premium, plan)
    }.stateIn(scope, SharingStarted.WhileSubscribed(5000), com.example.domain.model.SubscriptionTier.FREE)
    private var pendingPayPalOrderId: String =
        secureStorage.getString(StorageKeys.PENDING_PAYPAL_ORDER_ID, "") ?: ""
    private var pendingPlanId: String =
        secureStorage.getString(StorageKeys.PENDING_PAYPAL_PLAN_ID, "") ?: ""
    private val _plans = MutableStateFlow<List<com.example.data.ai.dto.SubscriptionPlan>>(emptyList())
    val plans: StateFlow<List<com.example.data.ai.dto.SubscriptionPlan>> = _plans.asStateFlow()
    fun loadPlans() {
        scope.launch {
            val result = payPalRepository.getPlans()
            if (result is Result.Success) {
                _plans.value = result.data.plans
            }
        }
    }
    private val _isCreatingOrder = MutableStateFlow(false)
    val isCreatingOrder: StateFlow<Boolean> = _isCreatingOrder.asStateFlow()
    private val _isCapturingOrder = MutableStateFlow(false)
    val isCapturingOrder: StateFlow<Boolean> = _isCapturingOrder.asStateFlow()
    fun initiatePayPalPayment(
        activity: android.app.Activity,
        planId: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (_isCreatingOrder.value) return
        _isCreatingOrder.value = true
        scope.launch {
            try {
                when (val result = payPalRepository.createOrder(planId)) {
                    is Result.Success -> {
                        pendingPayPalOrderId = result.data.orderId
                        pendingPlanId = planId
                        secureStorage.putString(StorageKeys.PENDING_PAYPAL_ORDER_ID, pendingPayPalOrderId)
                        secureStorage.putString(StorageKeys.PENDING_PAYPAL_PLAN_ID, pendingPlanId)
                        try {
                            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(result.data.approvalUrl)))
                            onSuccess()
                        } catch (_: Exception) {
                            onError("تعذر فتح صفحة PayPal")
                        }
                    }
                    is Result.Error -> onError("تعذر إنشاء طلب PayPal")
                }
            } finally {
                _isCreatingOrder.value = false
            }
        }
    }
    fun capturePayPalOrder(onSuccess: () -> Unit, onError: (String) -> Unit) {
        val orderId = pendingPayPalOrderId
        if (orderId.isBlank()) { onError("لا يوجد طلب دفع معلق"); return }
        // Single-flight (mirrors create): intent re-delivery on rotation /
        // process restore used to fire concurrent captures of the same order.
        if (_isCapturingOrder.value) return
        _isCapturingOrder.value = true
        scope.launch {
            try {
                when (val result = payPalRepository.captureOrder(orderId)) {
                    is Result.Success -> {
                        // Pending is cleared only AFTER the status check
                        // confirms (see checkSubscriptionStatus): if the
                        // status call fails, the pending order stays so the
                        // deep-link capture can be retried.
                        checkSubscriptionStatus(onSuccess, onError)
                    }
                    is Result.Error -> onError("تعذر تأكيد الدفع")
                }
            } finally {
                _isCapturingOrder.value = false
            }
        }
    }
    fun checkSubscriptionStatus(onSuccess: (() -> Unit)? = null, onError: ((String) -> Unit)? = null) {
        scope.launch {
            when (val result = payPalRepository.getSubscriptionStatus()) {
                is Result.Success -> {
                    val sub = result.data
                    _isPremium.value = sub.active
                    _subscriptionPlan.value = sub.planId
                    secureStorage.putBoolean(StorageKeys.IS_PREMIUM, sub.active)
                    secureStorage.putString(StorageKeys.SUBSCRIPTION_PLAN, sub.planId)
                    if (sub.active) secureStorage.putLong(StorageKeys.PREMIUM_SINCE, System.currentTimeMillis())
                    // Confirm-then-clear: only drop the pending order once the
                    // server confirms an ACTIVE subscription (a failed or
                    // still-inactive status keeps it retryable via the
                    // deep-link capture path).
                    if (sub.active) {
                        pendingPayPalOrderId = ""
                        pendingPlanId = ""
                        secureStorage.putString(StorageKeys.PENDING_PAYPAL_ORDER_ID, "")
                        secureStorage.putString(StorageKeys.PENDING_PAYPAL_PLAN_ID, "")
                    }
                    onSuccess?.invoke()
                }
                is Result.Error -> {
                    // Surface the failure instead of silently swallowing it:
                    // capturePayPalOrder's caller needs to know the payment
                    // could not be confirmed (pending order is kept).
                    onError?.invoke("تعذر تأكيد حالة الاشتراك")
                }
            }
        }
    }
    fun deepLinkCapturePayPal(orderId: String) {
        if (orderId.isBlank()) return
        // A deep link is just an ACTION_VIEW intent: any app on the device can
        // send it. Only capture the order this device actually started; never
        // adopt an order id supplied from outside (that would let a third party
        // force a capture of an arbitrary PayPal order).
        val pending = pendingPayPalOrderId.ifBlank {
            secureStorage.getString(StorageKeys.PENDING_PAYPAL_ORDER_ID, "") ?: ""
        }
        if (pending.isBlank() || orderId != pending) {
            android.util.Log.w("PayPal", "deep link ignored: order does not match the pending one")
            return
        }
        capturePayPalOrder({}, {})
    }
    fun cancelSubscription(onDone: ((Boolean) -> Unit)? = null) {
        scope.launch {
            when (val result = payPalRepository.cancelSubscription()) {
                is Result.Success -> {
                    checkSubscriptionStatus()
                    onDone?.invoke(true)
                }
                is Result.Error -> onDone?.invoke(false)
            }
        }
    }
}
