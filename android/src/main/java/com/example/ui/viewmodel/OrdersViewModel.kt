package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import com.example.data.repository.OrdersRepository
import com.example.data.repository.Order
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

@HiltViewModel
class OrdersViewModel @Inject constructor(
    val repository: OrdersRepository
) : ViewModel() {
    val orders: StateFlow<List<Order>> = repository.orders
    fun addOrder(product: com.example.data.database.ProductEntity, qty: Int = 1) = repository.addOrder(product, qty)
    fun removeOrder(id: String) = repository.removeOrder(id)
}
