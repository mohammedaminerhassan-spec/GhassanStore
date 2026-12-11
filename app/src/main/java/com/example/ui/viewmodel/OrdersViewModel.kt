package com.example.ui.viewmodel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.repository.OrdersRepository
import com.example.data.repository.Order
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
@HiltViewModel
class OrdersViewModel @Inject constructor(
    private val repository: OrdersRepository
) : ViewModel() {
    /** Exposed for ProductDetails (was: direct repository access from UI). */
    suspend fun submitOrder(
        product: com.example.data.database.ProductEntity,
        quantity: Int = 1,
        requireServer: Boolean = false
    ): Result<String> = repository.submitOrder(product, quantity, requireServer)
    val orders: StateFlow<List<Order>> = repository.orders
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    fun refresh() {
        if (_isLoading.value) return
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                if (!repository.refreshOrders()) _error.value = "تعذر تحميل الطلبات. تحقق من الاتصال."
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _error.value = "تعذر تحميل الطلبات. تحقق من الاتصال."
            } finally {
                _isLoading.value = false
            }
        }
    }
    fun addOrder(product: com.example.data.database.ProductEntity, qty: Int = 1) = repository.addOrder(product, qty)
    fun removeOrder(id: String) = repository.removeOrder(id)
    // Server-backed cancel (restocks + syncs to other devices); the
    // repository rolls the optimistic status back if the call fails.
    fun cancelOrder(id: String) {
        // Defense in depth mirroring OrdersScreen: never cancel an order that
        // has shipped / been delivered / already been cancelled.
        val order = orders.value.firstOrNull { it.id == id } ?: return
        if (order.status != "confirmed" && order.status != "pending_sync") return
        repository.updateStatus(id, "cancelled")
    }
}
