package com.ghassanstore.app.ui.viewmodel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ghassanstore.app.data.repository.OrdersRepository
import com.ghassanstore.app.data.repository.Order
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
    suspend fun submitOrder(
        product: com.ghassanstore.app.data.database.ProductEntity,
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
    fun addOrder(product: com.ghassanstore.app.data.database.ProductEntity, qty: Int = 1) = repository.addOrder(product, qty)
    fun removeOrder(id: String) = repository.removeOrder(id)
    fun cancelOrder(id: String) {
        val order = orders.value.firstOrNull { it.id == id } ?: return
        if (order.status != "pending" && order.status != "pending_sync") return
        repository.updateStatus(id, "cancelled")
    }
}
