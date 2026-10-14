package com.example.data.repository

import com.example.core.security.SecureStorage
import com.example.data.database.ProductEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import java.util.UUID

data class Order(
    val id: String = UUID.randomUUID().toString(),
    val product: ProductEntity,
    val quantity: Int = 1,
    val status: String = "pending",
    val createdAt: Long = System.currentTimeMillis()
)

@Singleton
class OrdersRepository @Inject constructor(
    private val secureStorage: SecureStorage,

    private val orderApi: com.example.data.ai.remote.OrderApiService? = null,

    @com.example.core.common.ApplicationScope private val appScope: kotlinx.coroutines.CoroutineScope
) {
    private val _orders = MutableStateFlow<List<Order>>(emptyList())
    val orders: StateFlow<List<Order>> = _orders.asStateFlow()

    private val loaded = java.util.concurrent.atomic.AtomicBoolean(false)
    private val pendingAdds = java.util.concurrent.ConcurrentLinkedQueue<Order>()

    private val stateLock = Any()

    init {
        appScope.launch(Dispatchers.IO) {
            val persisted = loadOrders()
            val merged = synchronized(stateLock) {
                val buffered = pendingAdds.toList()
                pendingAdds.clear()
                loaded.set(true)
                (buffered + persisted).distinctBy { it.id }
            }
            _orders.value = merged
            persist(merged)
        }
    }

    private fun loadOrders(): List<Order> {

        return try {
            val json = secureStorage.getString(KEY, null) ?: return emptyList()
            if (json.isBlank()) return emptyList()
            val arr = org.json.JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val p = o.optJSONObject("product") ?: continue
                    add(
                        Order(
                            id = o.optString("id", UUID.randomUUID().toString()),
                            product = ProductEntity(
                                id = p.optString("id", ""),
                                title = p.optString("title", ""),
                                description = p.optString("description", ""),
                                category = p.optString("category", ""),
                                quantity = p.optInt("quantity", 0),
                                price = p.optDouble("price", 0.0),
                                currency = p.optString("currency", "MAD"),
                                logoUri = p.optString("logo_uri", ""),
                                imagesUris = p.optString("images_uris", ""),
                                reelsUri = "",
                                merchantId = p.optString("merchant_id", ""),
                                merchantName = p.optString("merchant_name", ""),
                                merchantPhone = p.optString("merchant_phone", "")
                            ),
                            quantity = o.optInt("quantity", 1).coerceIn(1, 999),
                            status = o.optString("status", "pending").takeIf {
                                it == "pending" || it == "shipped" || it == "delivered"
                            } ?: "pending",
                            createdAt = o.optLong("created_at", System.currentTimeMillis())
                        )
                    )
                }
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun persist(orders: List<Order>) {
        try {
            val arr = org.json.JSONArray()
            for (o in orders.take(200)) {
                val p = org.json.JSONObject()
                    .put("id", o.product.id)
                    .put("title", o.product.title)
                    .put("description", o.product.description)
                    .put("category", o.product.category)
                    .put("quantity", o.product.quantity)
                    .put("price", o.product.price)
                    .put("currency", o.product.currency)
                    .put("logo_uri", o.product.logoUri)
                    .put("images_uris", o.product.imagesUris)
                    .put("merchant_id", o.product.merchantId)
                    .put("merchant_name", o.product.merchantName)
                    .put("merchant_phone", o.product.merchantPhone)
                arr.put(
                    org.json.JSONObject()
                        .put("id", o.id)
                        .put("product", p)
                        .put("quantity", o.quantity)
                        .put("status", o.status)
                        .put("created_at", o.createdAt)
                )
            }
            secureStorage.putString(KEY, arr.toString())
        } catch (_: Exception) {  }
    }

    suspend fun placeServerOrder(
        productId: String,
        quantity: Int
    ): com.example.data.ai.dto.ServerOrderDto? {
        val api = orderApi ?: return null
        if (productId.isBlank()) return null
        val q = quantity.coerceIn(1, 999)
        val idem = UUID.randomUUID().toString()
        return try {
            val resp = api.createOrder(
                com.example.data.ai.dto.CreateOrderRequest(
                    productId = productId,
                    quantity = q,
                    idempotencyKey = idem,
                    id = idem
                )
            )
            if (!resp.isSuccessful) null else resp.body()?.order?.takeIf { it.id.isNotBlank() }
        } catch (_: Exception) { null }
    }

    suspend fun submitOrder(product: ProductEntity, quantity: Int = 1): Result<String> =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            val qty = quantity.coerceIn(1, 999)
            val order = Order(product = product, quantity = qty)
            val updated = synchronized(stateLock) {
                val next = listOf(order) + _orders.value
                _orders.value = next
                next
            }
            persist(updated)

            val api = orderApi ?: return@withContext Result.success(order.id)

            try {
                val server = placeServerOrder(product.id, qty)
                if (server != null) {
                    val reconciled = synchronized(stateLock) {
                        val next = _orders.value.map {
                            if (it.id == order.id) it.copy(status = server.status) else it
                        }
                        _orders.value = next
                        next
                    }
                    persist(reconciled)
                }
                Result.success(server?.id ?: order.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val rolled = synchronized(stateLock) {
                    val next = _orders.value.filterNot { it.id == order.id }
                    _orders.value = next
                    next
                }
                persist(rolled)
                Result.failure(e)
            }
        }

    fun addOrder(product: ProductEntity, quantity: Int = 1) {
        val order = Order(product = product, quantity = quantity.coerceIn(1, 999))
        val updated = synchronized(stateLock) {
            if (!loaded.get()) {
                pendingAdds.add(order)
                _orders.value = _orders.value + order
                return@synchronized _orders.value
            }
            val next = listOf(order) + _orders.value
            _orders.value = next
            next
        }
        persist(updated)

        val api = orderApi ?: return

        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val server = placeServerOrder(product.id, quantity.coerceIn(1, 999))
                if (server != null) {
                    val reconciled = synchronized(stateLock) {
                    val next = _orders.value.map {
                        if (it.id == order.id) it.copy(status = server.status) else it
                    }
                    _orders.value = next
                    next
                }
                    persist(reconciled)
                }
            } catch (_: Exception) {  }
        }
    }

    fun removeOrder(orderId: String) {
        val updated = synchronized(stateLock) {
            val next = _orders.value.filter { it.id != orderId }
            _orders.value = next
            next
        }
        persist(updated)
    }

    fun updateStatus(orderId: String, status: String) {
        if (status != "pending" && status != "shipped" && status != "delivered") return
        val updated = synchronized(stateLock) {
            val next = _orders.value.map { if (it.id == orderId) it.copy(status = status) else it }
            _orders.value = next
            next
        }
        persist(updated)
    }

    fun clearAll() {
        synchronized(stateLock) {
            pendingAdds.clear()
            loaded.set(true)
            _orders.value = emptyList()
        }
        persist(emptyList())
    }

    suspend fun refreshOrders() {
        val api = orderApi ?: return
        try {
            val resp = api.listOrders("buyer", 100, 0)
            if (!resp.isSuccessful) return
            val server = resp.body()?.orders ?: return
            if (server.isEmpty()) return
            val byId = server.associateBy { it.id }
            val merged = synchronized(stateLock) {
                val next = _orders.value.map { local ->
                    val remote = byId[local.id]
                    if (remote != null) local.copy(status = remote.status) else local
                }
                _orders.value = next
                next
            }
            persist(merged)
        } catch (_: Exception) {  }
    }

    fun getOrdersCount(): Int = _orders.value.size

    companion object {
        private const val KEY = "orders_json"
    }
}
